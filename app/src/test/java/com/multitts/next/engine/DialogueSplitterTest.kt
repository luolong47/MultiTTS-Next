package com.multitts.next.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DialogueSplitterTest {
    @Test fun pairsEachSupportedOpeningWithItsOwnClosingMark() {
        for ((left, right) in listOf('“' to '”', '「' to '」', '『' to '』', '"' to '"')) {
            checkSegments("他说：${left}你好。${right}转身走了。", "他说：" to false, "你好。" to true, "转身走了。" to false)
        }
    }

    @Test fun ignoresMismatchedClosingMarks() {
        checkSegments("“你好」仍在说话。”结束。", "你好」仍在说话。" to true, "结束。" to false)
        checkSegments("“你好」仍在说话。", "你好」仍在说话。" to true)
    }

    @Test fun preservesNestedQuotesIncludingSameKind() {
        checkSegments("“他说‘好’又说“再见”。”旁白。", "他说‘好’又说“再见”。" to true, "旁白。" to false)
        checkSegments("「他说『好』。」旁白。", "他说『好』。" to true, "旁白。" to false)
    }

    @Test fun keepsInlineEmphasisInNarration() {
        val text = "他被称为“修罗”，却不知道这个“东西”是什么。"
        checkSegments(text, text to false)
    }

    @Test fun recognizesLongInlineDialogueAndPauseBoundaries() {
        checkSegments("他对我说“我们明天早上一起去山上看看吧！”后来他走了。", "他对我说" to false,
            "我们明天早上一起去山上看看吧！" to true, "后来他走了。" to false)
        checkSegments("他停住了，“走吧。”", "他停住了，" to false, "走吧。" to true)
    }

    @Test fun handlesMissingOpeningAndClosingMarks() {
        checkSegments("他说：“话还没说完", "他说：" to false, "话还没说完" to true)
        checkSegments("上一段。\n话还没说完」旁白。", "上一段。\n" to false, "话还没说完" to true, "旁白。" to false)
        checkSegments("这句话只有直引号结尾\"\n旁白。", "这句话只有直引号结尾" to true, "\n旁白。" to false)
    }

    @Test fun handlesMultilineSpeechAndRepeatedOpeningMarks() {
        for (text in listOf("“第一段。\n第二段。”随后离开。", "“第一段。\n“第二段。”随后离开。")) {
            checkSegments(text, "第一段。\n第二段。" to true, "随后离开。" to false)
        }
        checkSegments("\"第一段。\n\"随后离开。", "第一段。\n" to true, "随后离开。" to false)
    }

    @Test fun startsEachRequestWithAnEmptyStack() {
        checkSegments("「没有结束", "没有结束" to true)
        checkSegments("纯旁白，无引号。", "纯旁白，无引号。" to false)
    }

    @Test fun openingBeforeTheExpectedCloseDiscardsContinuation() {
        for ((opening, closing) in listOf('“' to '”', '「' to '」', '『' to '』', '"' to '"', '‘' to '’')) {
            val text = "李四说道：${opening}轮到我了。${closing}”"
            assertEquals(DialogueSplitter.segments(text, false), DialogueSplitter.segments(text, false, '”'))
            assertFalse(DialogueSplitter.segments(text, false, '”').any { it.continuation })
        }
        assertEquals(listOf(DialogueSplitter.Segment("新说话人。", true)),
            DialogueSplitter.segments("\"新说话人。\"", false, '"'))
        for (separator in listOf("", "\n")) {
            assertEquals(listOf(DialogueSplitter.Segment("接着说完。", true, continuation = true),
                DialogueSplitter.Segment("${separator}李四说道：", false), DialogueSplitter.Segment("轮到我了。", true)),
                DialogueSplitter.segments("接着说完。\"${separator}李四说道：\"轮到我了。\"", false, '"'))
        }
    }

    private fun checkSegments(text: String, vararg expected: Pair<String, Boolean>) {
        assertEquals(expected.toList(), DialogueSplitter.split(text))
    }
}
