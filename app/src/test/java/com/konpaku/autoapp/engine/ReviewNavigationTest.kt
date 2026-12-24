package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.StepAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewNavigationTest {
    @Test fun problemsOpenTheirActualBranchAndSkipCleanSiblings() {
        val issue = ReviewItem(0,ReviewStatus.PROBLEM,"目标不匹配")
        val loop = ReviewItem(1,ReviewStatus.INCOMPLETE,"循环",children=listOf(ChildReview(true,issue)))
        val branch = ReviewItem(2,ReviewStatus.MATCHED,"条件",children=listOf(
            ChildReview(true,issue.copy(status=ReviewStatus.MATCHED)),
            ChildReview(false,loop)))
        val nested = StepAddress(0,StepAddress(1,StepAddress(2),false))
        assertEquals(setOf(nested,StepAddress(3)),listOf(branch,issue.copy(index=3)).reviewTargets())
    }
}
