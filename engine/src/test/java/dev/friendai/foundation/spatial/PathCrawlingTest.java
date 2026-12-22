package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.GridCellView;
import org.junit.jupiter.api.Test;

class PathCrawlingTest {
    private static Path search(GridCellView view, Node start, GoalPoint goal) {
        SearchResult result = new PathSearch(view, CostModel.DEFAULTS, goal, start, new SearchOptions(20_000, 64, 0, 1))
                .step(Long.MAX_VALUE, System::nanoTime);
        return result.status() == SearchResult.Status.FOUND ? result.path() : null;
    }

    private static boolean hasCrawl(Path path) {
        return path.steps().stream().anyMatch(step -> step.move() == Move.CRAWL);
    }

    @Test
    void crawlsThroughAOneBlockTunnelBetweenUprightEnds() {
        // Floor, a one-high feet row, and a low ceiling from x=2..8 with open cells at both ends.
        GridCellView view = new GridCellView("###########", "...........", "..#######..");
        Node tunnel = new Node(5, 1, 0);
        assertFalse(Standable.at(view, tunnel), "the upright body cannot fit under the ceiling");
        assertTrue(Standable.crawlable(view, tunnel), "a low body fits the one-block tunnel");
        Path path = search(view, new Node(0, 1, 0), new GoalPoint(10.5, 1, 0.5, 0.5, 0.5));
        assertTrue(path != null, "the tunnel should be reachable by crawling");
        assertTrue(hasCrawl(path), "the route must use crawl steps, got " + path.steps());
        long crawls =
                path.steps().stream().filter(step -> step.move() == Move.CRAWL).count();
        assertTrue(crawls >= 5, "the whole low passage is crawled, got " + crawls);
        assertEquals(10, path.end().x());
    }

    @Test
    void aLowDeadEndWithoutAnUprightExitIsNotAGoal() {
        GridCellView view = new GridCellView("###########", "...........", "..ppppppppp");
        assertTrue(Standable.crawlable(view, new Node(5, 1, 0)));
        assertFalse(Standable.at(view, new Node(10, 1, 0)));
        Path dead = search(view, new Node(0, 1, 0), new GoalPoint(10.5, 1, 0.5, 0.5, 0.5));
        assertTrue(dead == null, "a crouch-only dead end has no standable goal: " + (dead == null ? "" : dead.steps()));
    }
}
