package com.ashchan.cloudsaver.transfer

import com.ashchan.cloudsaver.core.model.DriveFile
import com.ashchan.cloudsaver.core.model.ShareNode
import com.ashchan.cloudsaver.core.model.VideoTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 转存前分类、同集去重与裁剪：
 * - 命中的转、未命中的不转、剧场版跳过
 * - 同一集有「重置版 / V2」时只留一个
 * - 裁剪后的树不该再带空目录
 */
class TransferClassifierTest {

    private fun dir(fid: String, name: String, children: List<ShareNode> = emptyList()) =
        ShareNode(DriveFile(fid = fid, name = name, isDir = true), children, 0)

    private fun file(fid: String, name: String, size: Long = 0) =
        ShareNode(DriveFile(fid = fid, name = name, isDir = false, size = size), emptyList(), 0)

    private fun tree(vararg children: ShareNode) =
        ShareNode(DriveFile(fid = "root", name = "分享根目录", isDir = true), children.toList(), 0)

    @Test
    fun `命中的留下 未命中的裁掉`() {
        val t = tree(
            dir("s1", "某某剧", listOf(
                file("f1", "某某剧.S01E01.mkv"),
                file("f2", "某某剧.S01E02.mkv"),
                file("f3", "幕后花絮.mkv"),
                file("f4", "分享说明.txt"),
            ))
        )
        val plan = TransferClassifier.plan(t, filterEnabled = true)
        assertEquals(2, plan.kept.size)
        // 「幕后花絮」是噪声（不算未命中），.txt 不是视频
        assertEquals(0, plan.unmatched.size)
        val pruned = plan.tree
        assertEquals(1, pruned.children.size)
        assertEquals(setOf("某某剧.S01E01.mkv", "某某剧.S01E02.mkv"),
            pruned.children.first().children.map { it.name }.toSet())
    }

    @Test
    fun `同集多版本只留重置版`() {
        val t = tree(
            dir("s1", "某某剧", listOf(
                file("f1", "某某剧.S01E01.mkv"),
                file("f2", "某某剧.S01E01.重置版.mkv"),
                file("f3", "某某剧.S01E02.mkv"),
            ))
        )
        val plan = TransferClassifier.plan(t, filterEnabled = true)
        assertEquals(2, plan.distinctEpisodes)
        assertEquals(2, plan.kept.size)
        assertEquals(1, plan.duplicates.size)
        assertTrue(plan.kept.any { it.name.contains("重置版") })
    }

    @Test
    fun `剧场版不进转存也不进集数`() {
        val t = tree(
            dir("s1", "某某剧", listOf(
                file("f1", "某某剧.S01E01.mkv"),
                file("f2", "某某剧 剧场版.mp4"),
            ))
        )
        val plan = TransferClassifier.plan(t)
        assertEquals(1, plan.kept.size)
        assertEquals(1, plan.movies.size)
        assertEquals(1, plan.distinctEpisodes)
    }

    @Test
    fun `未选命名规则时按原样保留全部视频`() {
        val t = tree(
            dir("s1", "某某剧", listOf(
                file("f1", "a.mkv"),
                file("f2", "b.mkv"),
            ))
        )
        val plan = TransferClassifier.plan(t, filterEnabled = false)
        assertEquals(2, plan.kept.size)
        assertNotNull(plan.tree.children.firstOrNull())
        assertTrue(plan.summary().contains("按原名转存 2 个视频"))
    }

    @Test
    fun `全部未命中时裁剪结果没有视频`() {
        val t = tree(dir("s1", "某某剧", listOf(file("f1", "预告.mkv"))))
        val plan = TransferClassifier.plan(t, filterEnabled = true)
        assertTrue(plan.kept.isEmpty())
        assertNull(plan.tree.children.firstOrNull()?.children?.firstOrNull())
    }

    @Test
    fun `多季按各自季号去重`() {
        val t = tree(
            dir("s2", "Season 2", listOf(
                file("a1", "Show.S02E01.mkv"),
                file("a2", "Show.S02E02.mkv"),
            )),
            dir("s1", "Season 1", listOf(
                file("b1", "Show.S01E01.mkv"),
            ))
        )
        val plan = TransferClassifier.plan(t)
        assertEquals(3, plan.kept.size)
        assertEquals(3, plan.distinctEpisodes)
        assertEquals(setOf("Season 2", "Season 1"), plan.tree.children.map { it.name }.toSet())
    }

    @Test
    fun `排除词跟着任务走 彩蛋默认不排除`() {
        val t = tree(
            dir("s1", "某某剧", listOf(
                file("f1", "某某剧.S01E01.mkv"),
                file("f2", "某某剧.S01E02.彩蛋.mkv"),
                file("f3", "某某剧.S01E03.预告.mkv"),
            ))
        )
        // 默认词表只有 预告/花絮/sample/trailer：彩蛋算正片，照转
        val plan = TransferClassifier.plan(t)
        assertEquals(listOf("某某剧.S01E03.预告.mkv"), plan.noiseNames)
        assertTrue(plan.kept.any { it.name.contains("彩蛋") })

        // 用户点亮「彩蛋」后才排除
        val litAll = TransferClassifier.plan(
            t,
            TransferClassifier.Options(excludeWords = VideoTypes.KNOWN_EXCLUDE_WORDS),
        )
        assertEquals(2, litAll.noiseNames.size)
        assertEquals(1, litAll.kept.size)
        assertTrue(litAll.summary().contains("关键词排除 2 个"))
    }

    @Test
    fun `小于阈值的文件跳过 大小未知的保留`() {
        val tenMb = 10L * 1024 * 1024
        val bigMb = 300L * 1024 * 1024
        val t = tree(
            dir("s1", "某某剧", listOf(
                file("f1", "某某剧.S01E01.mkv", tenMb),
                file("f2", "某某剧.S01E02.mkv", bigMb),
                // 大小未知（0）：判断不了就别误杀
                file("f3", "某某剧.S01E03.mkv"),
            ))
        )
        val plan = TransferClassifier.plan(
            t,
            TransferClassifier.Options(minBytes = 50L * 1024 * 1024),
        )
        assertEquals(listOf("某某剧.S01E01.mkv"), plan.smallNames)
        assertEquals(2, plan.kept.size)
        assertTrue(plan.summary().contains("小于 50 MB 1 个跳过"))
        // 阈值 0 = 关闭，一个都不跳
        val off = TransferClassifier.plan(t, TransferClassifier.Options(minBytes = 0))
        assertTrue(off.smallNames.isEmpty())
        assertEquals(3, off.kept.size)
    }

    @Test
    fun `阈值与小文件在未选命名规则时也生效`() {
        val t = tree(
            dir("s1", "某某剧", listOf(
                file("f1", "a.mkv", 5L * 1024 * 1024),
                file("f2", "b.mkv", 200L * 1024 * 1024),
            ))
        )
        val plan = TransferClassifier.plan(
            t,
            TransferClassifier.Options(filterEnabled = false, minBytes = 50L * 1024 * 1024),
        )
        assertEquals(1, plan.kept.size)
        assertEquals(1, plan.smallNames.size)
        assertTrue(plan.summary().contains("按原名转存 1 个视频"))
        assertTrue(plan.summary().contains("小于 50 MB 1 个跳过"))
    }
}
