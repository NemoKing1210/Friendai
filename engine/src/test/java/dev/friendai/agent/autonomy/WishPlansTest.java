package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.tools.ToolGroup;
import org.junit.jupiter.api.Test;

class WishPlansTest {
    @Test
    void aWishIsReadTheWayTheSameWordsWouldBeOrdered() {
        assertTrue(
                WishPlans.groupsWanted("chop some wood").contains(ToolGroup.GATHERING),
                "a gathering verb names gathering");
        assertTrue(
                WishPlans.groupsWanted("build a tower").contains(ToolGroup.BLUEPRINT), "a build verb names blueprints");
        assertTrue(WishPlans.groupsWanted("").isEmpty(), "an empty wish names nothing");
        assertTrue(WishPlans.groupsWanted(null).isEmpty(), "a missing wish names nothing");
    }

    @Test
    void aRefusalNamesTheWishAndStaysBounded() {
        assertTrue(WishPlans.refusal("build a tower").contains("build a tower"), "the owner hears their own wish");
        assertTrue(WishPlans.refusal("x".repeat(400)).length() <= 200, "the line stays inside one chat line");
        assertFalse(WishPlans.refusal("").isBlank(), "even an empty wish has an honest line");
    }
}
