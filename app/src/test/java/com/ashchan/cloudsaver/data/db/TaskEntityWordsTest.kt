package com.ashchan.cloudsaver.data.db

import com.ashchan.cloudsaver.core.model.VideoTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 排除词的落库口径：
 * - 默认词表必须与 [VideoTypes.DEFAULT_EXCLUDE_WORDS] 一致（UI 点亮状态按它算「是否改动」）；
 * - 逗号串解析要认中英文逗号、去空去重，且不丢顺序。
 */
class TaskEntityWordsTest {

    @Test
    fun `默认词表与 UI 词表同源`() {
        assertEquals(
            VideoTypes.DEFAULT_EXCLUDE_WORDS,
            TaskEntity.parseWords(TaskEntity.DEFAULT_EXCLUDE_WORDS),
        )
        assertTrue(VideoTypes.KNOWN_EXCLUDE_WORDS.containsAll(TaskEntity.parseWords(TaskEntity.DEFAULT_EXCLUDE_WORDS)))
    }

    @Test
    fun `词表解析去空去重并保持顺序`() {
        assertEquals(
            listOf("预告", "sample", "自定义"),
            TaskEntity.parseWords("预告, ，sample，自定义,预告, "),
        )
        assertEquals(emptyList<String>(), TaskEntity.parseWords(""))
    }

    @Test
    fun `词表回写为逗号串`() {
        assertEquals("预告,sample", TaskEntity.formatWords(listOf("预告 ", "sample", "预告")))
        assertEquals("", TaskEntity.formatWords(emptyList()))
    }
}
