package org.example;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for ConsistentHashRing — focused on distribution quality.
 *
 * Test categories:
 *
 *  A. Correctness        — routing is deterministic, consistent, non-null
 *  B. Distribution       — keys spread evenly across nodes (the core property)
 *  C. Remapping          — only ~1/N keys move on node add/remove
 *  D. Virtual node count — more vnodes = better distribution (proven empirically)
 *  E. Edge cases         — empty ring, single node, duplicate add, remove nonexistent
 *
 * Statistical approach:
 *  We can't assert exact counts (hashing is probabilistic), so we assert
 *  that each node's share stays within an acceptable tolerance of the ideal.
 *
 *  Ideal share per node  = 1 / nodeCount          (e.g. 33.3% for 3 nodes)
 *  Acceptable tolerance  = ±10% of total keys      (configurable per test)
 *
 *  Example: 3 nodes, 10,000 keys → ideal = 3333 keys each
 *           Acceptable range: 2333 – 4333 (±1000, i.e. ±10%)
 *
 * To run:
 *   Add JUnit 5 to your project:
 *     Maven:  org.junit.jupiter:junit-jupiter:5.10.0
 *     Gradle: testImplementation 'org.junit.jupiter:junit-jupiter:5.10.0'
 *   Then: mvn test  OR  gradle test  OR run directly in IntelliJ/VS Code
 */
class ConsistentHashRingTest {

  // ── Constants ─────────────────────────────────────────────────────────────

  private static final int    KEY_COUNT        = 10_000;
  private static final int    DEFAULT_VNODES   = 150;
  private static final double TOLERANCE        = 0.10;   // ±10% of total keys
  private static final double REMAP_TOLERANCE  = 0.05;   // ±5% on remap assertions

  // ── Helpers ───────────────────────────────────────────────────────────────

  /** Generate a reproducible list of N keys. Seed fixed so tests are deterministic. */
  private List<String> generateKeys(int count) {
    Random rng = new Random(42);                        // fixed seed = repeatable
    List<String> keys = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      keys.add("key:" + rng.nextInt(10_000_000));
    }
    return keys;
  }

  /** Route all keys and return a map of nodeName → count. */
  private Map<String, Integer> getDistribution(ConsistentHashRing ring, List<String> keys) {
    Map<String, Integer> dist = new HashMap<>();
    for (String node : ring.getPhysicalNodes()) dist.put(node, 0);
    for (String key : keys) {
      String node = ring.getNode(key);
      assertNotNull(node, "getNode() returned null for key: " + key);
      dist.merge(node, 1, Integer::sum);
    }
    return dist;
  }

  /**
   * Core distribution assertion.
   *
   * Asserts that every node's key count is within `toleranceFraction` of
   * the ideal even share.
   *
   * Example: 3 nodes, 10,000 keys, tolerance=0.10
   *   ideal = 3333
   *   allowed range = [3333 - 1000, 3333 + 1000] = [2333, 4333]
   */
  private void assertEvenDistribution(Map<String, Integer> distribution,
                                      int totalKeys,
                                      double toleranceFraction,
                                      String context) {
    int nodeCount   = distribution.size();
    double ideal    = (double) totalKeys / nodeCount;
    double maxDelta = toleranceFraction * totalKeys;

    System.out.printf("  [%s] ideal=%.0f  tolerance=±%.0f  range=[%.0f, %.0f]%n",
        context, ideal, maxDelta, ideal - maxDelta, ideal + maxDelta);

    for (Map.Entry<String, Integer> e : distribution.entrySet()) {
      double actual = e.getValue();
      double pct    = 100.0 * actual / totalKeys;
      System.out.printf("    %-14s  %5d keys  (%.1f%%)%n", e.getKey(), e.getValue(), pct);

      assertTrue(
          Math.abs(actual - ideal) <= maxDelta,
          String.format("[%s] Node '%s' has %d keys (%.1f%%) — outside tolerance of ±%.0f from ideal %.0f",
              context, e.getKey(), (int) actual, pct, maxDelta, ideal)
      );
    }
  }

  /** Compute standard deviation of distribution values. */
  private double stdDev(Map<String, Integer> distribution) {
    double mean     = distribution.values().stream().mapToInt(i -> i).average().orElse(0);
    double variance = distribution.values().stream()
        .mapToDouble(c -> Math.pow(c - mean, 2))
        .average().orElse(0);
    return Math.sqrt(variance);
  }

  // =========================================================================
  //  A. CORRECTNESS TESTS
  // =========================================================================

  @Nested
  @DisplayName("A. Correctness")
  class CorrectnessTests {

    @Test
    @DisplayName("A1 — same key always routes to same node (determinism)")
    void testDeterministicRouting() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      List<String> keys = generateKeys(1000);

      for (String key : keys) {
        String first  = ring.getNode(key);
        String second = ring.getNode(key);
        String third  = ring.getNode(key);

        assertEquals(first, second,
            "Same key returned different node on 2nd call: " + key);
        assertEquals(second, third,
            "Same key returned different node on 3rd call: " + key);
      }
    }

    @Test
    @DisplayName("A2 — getNode never returns null when ring is non-empty")
    void testNoNullReturns() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");

      generateKeys(KEY_COUNT).forEach(key ->
          assertNotNull(ring.getNode(key), "getNode() returned null for: " + key)
      );
    }

    @Test
    @DisplayName("A3 — getNode returns null on empty ring (no NPE)")
    void testEmptyRingReturnsNull() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      assertNull(ring.getNode("any-key"),
          "Empty ring should return null, not throw");
    }

    @Test
    @DisplayName("A4 — routing only assigns keys to known nodes")
    void testRoutingOnlyToKnownNodes() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");
      Set<String> knownNodes = Set.of("server-A", "server-B", "server-C");

      generateKeys(KEY_COUNT).forEach(key -> {
        String routed = ring.getNode(key);
        assertTrue(knownNodes.contains(routed),
            "Key routed to unknown node '" + routed + "': " + key);
      });
    }

    @Test
    @DisplayName("A5 — ring state is correct after add and remove")
    void testRingSizeAfterMutations() {
      ConsistentHashRing ring = new ConsistentHashRing(150);

      ring.addNode("server-A");
      assertEquals(150, ring.getRingSize(), "After 1 node: ring should have 150 positions");

      ring.addNode("server-B");
      assertEquals(300, ring.getRingSize(), "After 2 nodes: ring should have 300 positions");

      ring.removeNode("server-A");
      assertEquals(150, ring.getRingSize(), "After removing 1: ring should have 150 positions");
    }
  }

  // =========================================================================
  //  B. DISTRIBUTION TESTS
  // =========================================================================

  @Nested
  @DisplayName("B. Distribution")
  class DistributionTests {

    @Test
    @DisplayName("B1 — 3 nodes: each gets ~33% of keys (±10%)")
    void testDistribution3Nodes() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, Integer> dist = getDistribution(ring, keys);

      System.out.println("\n  B1 — 3-node distribution:");
      assertEvenDistribution(dist, KEY_COUNT, TOLERANCE, "3 nodes");
    }

    @Test
    @DisplayName("B2 — 5 nodes: each gets ~20% of keys (±10%)")
    void testDistribution5Nodes() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      for (int i = 1; i <= 5; i++) ring.addNode("server-" + i);

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, Integer> dist = getDistribution(ring, keys);

      System.out.println("\n  B2 — 5-node distribution:");
      assertEvenDistribution(dist, KEY_COUNT, TOLERANCE, "5 nodes");
    }

    @Test
    @DisplayName("B3 — 10 nodes: each gets ~10% of keys (±10%)")
    void testDistribution10Nodes() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      for (int i = 1; i <= 10; i++) ring.addNode("server-" + i);

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, Integer> dist = getDistribution(ring, keys);

      System.out.println("\n  B3 — 10-node distribution:");
      assertEvenDistribution(dist, KEY_COUNT, TOLERANCE, "10 nodes");
    }

    @Test
    @DisplayName("B4 — std-dev across nodes is below 5% of total keys")
    void testStdDevBelowThreshold() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      Map<String, Integer> dist = getDistribution(ring, generateKeys(KEY_COUNT));
      double sd = stdDev(dist);
      double threshold = 0.05 * KEY_COUNT;   // 500 keys

      System.out.printf("%n  B4 — std-dev: %.1f  (threshold: %.1f)%n", sd, threshold);
      assertTrue(sd < threshold,
          String.format("Std-dev %.1f exceeds threshold %.1f — distribution too uneven", sd, threshold));
    }

    @Test
    @DisplayName("B5 — no single node exceeds 50% of all keys")
    void testNoNodeDominates() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, Integer> dist = getDistribution(ring, keys);

      dist.forEach((node, count) -> {
        double pct = 100.0 * count / KEY_COUNT;
        assertTrue(count < KEY_COUNT * 0.50,
            String.format("Node '%s' dominates with %.1f%% of keys", node, pct));
      });
    }

    @Test
    @DisplayName("B6 — distribution holds across different key namespaces")
    void testDistributionAcrossNamespaces() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      // Different key prefixes simulate real-world namespaces
      String[] prefixes = {"user:", "session:", "order:", "product:", "cache:"};

      for (String prefix : prefixes) {
        List<String> keys = IntStream.range(0, KEY_COUNT)
            .mapToObj(i -> prefix + i)
            .collect(Collectors.toList());

        Map<String, Integer> dist = getDistribution(ring, keys);
        System.out.printf("%n  B6 — namespace '%s':%n", prefix);
        assertEvenDistribution(dist, KEY_COUNT, TOLERANCE, "namespace " + prefix);
      }
    }
  }

  // =========================================================================
  //  C. REMAPPING TESTS
  // =========================================================================

  @Nested
  @DisplayName("C. Remapping on node add/remove")
  class RemappingTests {

    /**
     * Count how many keys changed their owning node between two snapshots.
     */
    private long countRemapped(Map<String, String> before, Map<String, String> after) {
      return before.keySet().stream()
          .filter(k -> after.containsKey(k) && !before.get(k).equals(after.get(k)))
          .count();
    }

    private Map<String, String> snapshot(ConsistentHashRing ring, List<String> keys) {
      Map<String, String> map = new HashMap<>();
      keys.forEach(k -> map.put(k, ring.getNode(k)));
      return map;
    }

    @Test
    @DisplayName("C1 — adding a 4th node remaps ~25% of keys (1/N)")
    void testRemappingOnAddNode() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, String> before = snapshot(ring, keys);

      ring.addNode("server-D");   // 4 nodes → ideal remap = 25%

      Map<String, String> after = snapshot(ring, keys);
      long remapped = countRemapped(before, after);
      double remappedPct = (double) remapped / KEY_COUNT;
      double expectedPct = 1.0 / 4;   // 25%

      System.out.printf("%n  C1 — remapped: %d / %d  (%.1f%%)  expected ~%.1f%%%n",
          remapped, KEY_COUNT, remappedPct * 100, expectedPct * 100);

      assertEquals(expectedPct, remappedPct, REMAP_TOLERANCE,
          String.format("Expected ~%.0f%% remapped, got %.1f%%",
              expectedPct * 100, remappedPct * 100));
    }

    @Test
    @DisplayName("C2 — removing a node remaps only that node's keys (~1/N)")
    void testRemappingOnRemoveNode() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, String> before = snapshot(ring, keys);

      ring.removeNode("server-B");   // 3→2 nodes, ~33% should remap

      Map<String, String> after = snapshot(ring, keys);
      long remapped = countRemapped(before, after);
      double remappedPct = (double) remapped / KEY_COUNT;
      double expectedPct = 1.0 / 3;   // 33%

      System.out.printf("%n  C2 — remapped: %d / %d  (%.1f%%)  expected ~%.1f%%%n",
          remapped, KEY_COUNT, remappedPct * 100, expectedPct * 100);

      assertEquals(expectedPct, remappedPct, REMAP_TOLERANCE,
          String.format("Expected ~%.0f%% remapped, got %.1f%%",
              expectedPct * 100, remappedPct * 100));
    }

    @Test
    @DisplayName("C3 — keys NOT owned by removed node are completely untouched")
    void testUnaffectedKeysOnRemoval() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, String> before = snapshot(ring, keys);

      // Identify which keys server-B owns BEFORE removal
      Set<String> bKeys = before.entrySet().stream()
          .filter(e -> "server-B".equals(e.getValue()))
          .map(Map.Entry::getKey)
          .collect(Collectors.toSet());

      ring.removeNode("server-B");
      Map<String, String> after = snapshot(ring, keys);

      // Keys NOT owned by B must not have moved
      long wronglyMoved = before.keySet().stream()
          .filter(k -> !bKeys.contains(k))                     // not B's key
          .filter(k -> !before.get(k).equals(after.get(k)))    // but moved anyway
          .count();

      System.out.printf("%n  C3 — server-B owned %d keys; wrongly moved non-B keys: %d%n",
          bKeys.size(), wronglyMoved);

      assertEquals(0, wronglyMoved,
          "Keys NOT owned by server-B should NEVER remap when server-B is removed");
    }

    @Test
    @DisplayName("C4 — after add then remove same node, routing is fully restored")
    void testAddThenRemoveRestoresRouting() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      List<String> keys = generateKeys(KEY_COUNT);
      Map<String, String> original = snapshot(ring, keys);

      ring.addNode("server-D");
      ring.removeNode("server-D");

      Map<String, String> restored = snapshot(ring, keys);

      long diff = keys.stream()
          .filter(k -> !original.get(k).equals(restored.get(k)))
          .count();

      System.out.printf("%n  C4 — diff after add+remove cycle: %d keys%n", diff);
      assertEquals(0, diff,
          "After adding and removing server-D, all routing must be identical to original");
    }
  }

  // =========================================================================
  //  D. VIRTUAL NODE COUNT TESTS
  // =========================================================================

  @Nested
  @DisplayName("D. Virtual node count impact")
  class VirtualNodeTests {

    @ParameterizedTest(name = "D1 — {0} virtual nodes: std-dev should decrease as vnodes increase")
    @ValueSource(ints = {1, 10, 50, 150, 300})
    void testStdDevDecreasesWithMoreVnodes(int vnodeCount) {
      ConsistentHashRing ring = new ConsistentHashRing(vnodeCount);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      Map<String, Integer> dist = getDistribution(ring, generateKeys(KEY_COUNT));
      double sd = stdDev(dist);

      System.out.printf("  D1 — vnodes=%-4d  std-dev=%.1f%n", vnodeCount, sd);

      // For 150+ vnodes, std-dev must be below 5% of total keys
      if (vnodeCount >= 150) {
        assertTrue(sd < KEY_COUNT * 0.05,
            String.format("With %d vnodes, std-dev %.1f should be below %d",
                vnodeCount, sd, (int)(KEY_COUNT * 0.05)));
      }
    }

    @Test
    @DisplayName("D2 — 1 virtual node produces noticeably worse distribution than 150")
    void testOneVnodeIsWorstThan150() {
      List<String> keys = generateKeys(KEY_COUNT);

      ConsistentHashRing low = new ConsistentHashRing(1);
      low.addNode("server-A"); low.addNode("server-B"); low.addNode("server-C");

      ConsistentHashRing high = new ConsistentHashRing(150);
      high.addNode("server-A"); high.addNode("server-B"); high.addNode("server-C");

      double sdLow  = stdDev(getDistribution(low, keys));
      double sdHigh = stdDev(getDistribution(high, keys));

      System.out.printf("%n  D2 — std-dev: 1 vnode=%.1f   150 vnodes=%.1f%n", sdLow, sdHigh);
      assertTrue(sdLow > sdHigh,
          "1 virtual node should produce worse (higher std-dev) distribution than 150");
    }
  }

  // =========================================================================
  //  E. EDGE CASE TESTS
  // =========================================================================

  @Nested
  @DisplayName("E. Edge cases")
  class EdgeCaseTests {

    @Test
    @DisplayName("E1 — single node: all keys route to it")
    void testSingleNodeGetsAllKeys() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");

      generateKeys(KEY_COUNT).forEach(key ->
          assertEquals("server-A", ring.getNode(key),
              "Single node must own all keys: " + key)
      );
    }

    @Test
    @DisplayName("E2 — duplicate addNode does not inflate ring size")
    void testDuplicateAddNodeIsIdempotent() {
      ConsistentHashRing ring = new ConsistentHashRing(150);
      ring.addNode("server-A");
      int sizeAfterFirst = ring.getRingSize();

      ring.addNode("server-A");   // duplicate — should be no-op
      int sizeAfterSecond = ring.getRingSize();

      assertEquals(sizeAfterFirst, sizeAfterSecond,
          "Duplicate addNode must not add more positions to the ring");
      assertEquals(150, sizeAfterFirst,
          "Ring should have exactly 150 positions after one addNode(150 vnodes)");
    }

    @Test
    @DisplayName("E3 — removing nonexistent node is a no-op (no exception, no state change)")
    void testRemoveNonexistentNodeIsNoOp() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      int sizeBefore = ring.getRingSize();

      assertDoesNotThrow(() -> ring.removeNode("server-Z"),
          "Removing nonexistent node must not throw");

      assertEquals(sizeBefore, ring.getRingSize(),
          "Ring size must not change when removing a nonexistent node");
    }

    @Test
    @DisplayName("E4 — routing after all nodes removed returns null")
    void testRoutingAfterFullDrain() {
      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.removeNode("server-A");
      ring.removeNode("server-B");

      assertNull(ring.getNode("any-key"),
          "Fully drained ring must return null, not throw");
    }

    @Test
    @DisplayName("E5 — re-adding a removed node restores identical positions")
    void testReAddRestoredIdenticalPositions() {
      List<String> keys = generateKeys(KEY_COUNT);

      ConsistentHashRing ring = new ConsistentHashRing(DEFAULT_VNODES);
      ring.addNode("server-A");
      ring.addNode("server-B");
      ring.addNode("server-C");

      // Snapshot original routing
      Map<String, String> original = new HashMap<>();
      keys.forEach(k -> original.put(k, ring.getNode(k)));

      // Remove then re-add server-B
      ring.removeNode("server-B");
      ring.addNode("server-B");

      // Routing must be byte-for-byte identical
      long diff = keys.stream()
          .filter(k -> !original.get(k).equals(ring.getNode(k)))
          .count();

      assertEquals(0, diff,
          "Re-adding server-B must restore all routing to original state");
    }

    @Test
    @DisplayName("E6 — two rings built identically produce identical routing")
    void testTwoIdenticalRingsAreEquivalent() {
      List<String> keys = generateKeys(KEY_COUNT);
      String[] nodes = {"server-A", "server-B", "server-C"};

      ConsistentHashRing ring1 = new ConsistentHashRing(DEFAULT_VNODES);
      ConsistentHashRing ring2 = new ConsistentHashRing(DEFAULT_VNODES);

      for (String n : nodes) { ring1.addNode(n); ring2.addNode(n); }

      long mismatches = keys.stream()
          .filter(k -> !ring1.getNode(k).equals(ring2.getNode(k)))
          .count();

      assertEquals(0, mismatches,
          "Two identically-built rings must route every key the same way");
    }
  }
}