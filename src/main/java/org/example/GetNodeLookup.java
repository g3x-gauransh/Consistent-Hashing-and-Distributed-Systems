package org.example;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Deep dive on getNode() — the lookup heart of consistent hashing.
 *
 * Covers:
 *  1. The basic lookup — what ceilingEntry does
 *  2. The wrap-around case — why firstEntry() is needed
 *  3. Every edge case (empty ring, single node, hash collision boundary)
 *  4. getNodeWithPosition() — debug variant showing exactly where on the ring a key lands
 *  5. getTopN() — finding N replicas for replication use-cases
 *  6. Visual trace for a small ring so you can see the lookup step by step
 */
public class GetNodeLookup {

  private final TreeMap<Long, String> ring = new TreeMap<>();
  private final Set<String> physicalNodes  = new HashSet<>();
  private final int virtualNodes;
  private final MessageDigest digest;

  public GetNodeLookup(int virtualNodes) {
    this.virtualNodes = virtualNodes;
    try { this.digest = MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException e) { throw new RuntimeException(e); }
  }

  // =========================================================================
  //  THE CORE LOOKUP
  // =========================================================================

  /**
   * Route a key to its owning node.
   *
   * Step by step:
   *
   *   1. Hash the key string to a Long — its position on the ring.
   *
   *   2. Call ring.ceilingEntry(keyPosition).
   *      This returns the Map.Entry<Long, String> whose Long key is the
   *      SMALLEST value >= keyPosition in the TreeMap.
   *      Translation: the first node at or after the key, going clockwise.
   *
   *   3. If ceilingEntry returns null, the key position is past every node
   *      on the ring. Wrap around by returning ring.firstEntry() — the
   *      node at the smallest position, i.e., the start of the ring.
   *
   *   4. Return the node name (.getValue()).
   *
   *  Time complexity: O(log n) where n = total virtual node positions.
   *  With 10 physical nodes × 150 virtual = 1500 positions → log2(1500) ≈ 11 comparisons.
   */
  public String getNode(String key) {
    // Edge case: nothing in the ring yet
    if (ring.isEmpty()) return null;

    // Step 1 — hash the key to a ring position
    long keyPosition = hash(key);

    // Step 2 — find the first node AT or AFTER this position (clockwise)
    Map.Entry<Long, String> entry = ring.ceilingEntry(keyPosition);

    // Step 3 — null means keyPosition is past the last node → wrap around
    if (entry == null) {
      entry = ring.firstEntry();
    }

    // Step 4 — return the physical node name
    return entry.getValue();
  }

  /**
   * Identical to getNode() — just written as the one-liner you'll often see.
   * Included so you can see both forms and know they're the same thing.
   */
  public String getNodeOneLiner(String key) {
    if (ring.isEmpty()) return null;
    long pos = hash(key);
    Map.Entry<Long, String> e = ring.ceilingEntry(pos);
    return (e != null ? e : ring.firstEntry()).getValue();
  }

  // =========================================================================
  //  DEBUG VARIANT — shows exactly what happened during the lookup
  // =========================================================================

  /**
   * Same algorithm as getNode(), but returns a full trace of the lookup.
   *
   * Useful for:
   *  - Understanding where on the ring a key landed
   *  - Debugging unexpected routing
   *  - Interview explanations
   */
  public LookupTrace getNodeWithTrace(String key) {
    if (ring.isEmpty()) return new LookupTrace(key, 0, null, null, false, "ring is empty");

    long keyPosition = hash(key);

    Map.Entry<Long, String> ceiling = ring.ceilingEntry(keyPosition);
    boolean wrapped = (ceiling == null);

    Map.Entry<Long, String> resolved = wrapped ? ring.firstEntry() : ceiling;

    // How far clockwise did we travel to find the node?
    long arcDistance = wrapped
        ? (Long.MAX_VALUE - keyPosition) + (resolved.getKey() - Long.MIN_VALUE)
        : resolved.getKey() - keyPosition;

    return new LookupTrace(
        key,
        keyPosition,
        resolved.getKey(),
        resolved.getValue(),
        wrapped,
        String.format("key '%s' → pos %d → %s → node '%s' (arc dist: %d)",
            key, keyPosition,
            wrapped ? "wrapped to firstEntry" : "ceilingEntry",
            resolved.getValue(),
            arcDistance)
    );
  }

  /**
   * Return the first N distinct physical nodes clockwise from the key.
   *
   * Used when you want replication: write to the primary node AND
   * the next 2 nodes clockwise (like Cassandra/DynamoDB do internally).
   *
   * Algorithm:
   *  - Start at ceilingEntry(keyPosition) — same as getNode()
   *  - Walk clockwise through the ring using higherEntry()
   *  - Collect node names, skipping virtual duplicates of already-seen nodes
   *  - Wrap around via firstEntry() when we pass the end
   *  - Stop when we have N distinct physical nodes
   *
   * @param key        The key to route
   * @param replicaCount  How many distinct nodes to return (e.g. 3)
   */
  public List<String> getTopN(String key, int replicaCount) {
    if (ring.isEmpty()) return Collections.emptyList();

    replicaCount = Math.min(replicaCount, physicalNodes.size());

    List<String> result     = new ArrayList<>();
    Set<String>  seen       = new HashSet<>();
    long         keyPos     = hash(key);

    // Start at the primary node (same as getNode)
    Map.Entry<Long, String> entry = ring.ceilingEntry(keyPos);
    if (entry == null) entry = ring.firstEntry();

    // Remember the starting position so we can detect a full loop
    long startPos = entry.getKey();
    boolean firstIteration = true;

    while (result.size() < replicaCount) {
      // Detect full loop — we've gone all the way around without finding enough nodes
      if (!firstIteration && entry.getKey() == startPos) break;
      firstIteration = false;

      String nodeName = entry.getValue();
      if (!seen.contains(nodeName)) {
        result.add(nodeName);
        seen.add(nodeName);
      }

      // Move one step clockwise
      Map.Entry<Long, String> next = ring.higherEntry(entry.getKey());
      entry = (next != null) ? next : ring.firstEntry();  // wrap
    }

    return result;
  }

  // =========================================================================
  //  RING MUTATIONS (same as before)
  // =========================================================================

  public void addNode(String name) {
    if (physicalNodes.contains(name)) return;
    physicalNodes.add(name);
    for (int i = 0; i < virtualNodes; i++) ring.put(hash(name + "#" + i), name);
  }

  public void removeNode(String name) {
    if (!physicalNodes.contains(name)) return;
    physicalNodes.remove(name);
    for (int i = 0; i < virtualNodes; i++) ring.remove(hash(name + "#" + i));
  }

  // =========================================================================
  //  VISUAL RING TRACER — for small rings only
  // =========================================================================

  /**
   * Print a numbered list of ring positions and show exactly where a key falls.
   * Only practical with a tiny virtual node count (e.g. 3) for readability.
   */
  public void printRingWithKey(String key) {
    long keyPos = hash(key);
    Map.Entry<Long, String> ceiling = ring.ceilingEntry(keyPos);
    boolean wrapped = ceiling == null;
    long resolvedPos = wrapped ? ring.firstKey() : ceiling.getKey();

    System.out.printf("%n  Ring positions for key '%s' (hash=%d):%n", key, keyPos);
    System.out.println("  ─────────────────────────────────────────────");

    int idx = 0;
    for (Map.Entry<Long, String> e : ring.entrySet()) {
      boolean isKey      = e.getKey() == keyPos;
      boolean isResolved = e.getKey() == resolvedPos;
      String  marker     = isResolved ? "  ◄── KEY ROUTES HERE" : "";
      System.out.printf("  [%3d]  pos=%-22d  node=%-12s%s%n",
          idx++, e.getKey(), e.getValue(), marker);
    }

    if (wrapped) {
      System.out.printf("%n  Key pos %d is past the last node → WRAPPED to firstEntry%n", keyPos);
    } else {
      System.out.printf("%n  Key pos %d < node pos %d → direct ceilingEntry%n",
          keyPos, resolvedPos);
    }
  }

  // =========================================================================
  //  HASHING
  // =========================================================================

  private long hash(String input) {
    digest.reset();
    byte[] b = digest.digest(input.getBytes(StandardCharsets.UTF_8));
    long r = 0L;
    for (int i = 0; i < 8; i++) r = (r << 8) | (b[i] & 0xFFL);
    return r;
  }

  // =========================================================================
  //  VALUE OBJECTS
  // =========================================================================

  public static class LookupTrace {
    public final String  key;
    public final long    keyPosition;
    public final Long    resolvedPosition;   // null if ring empty
    public final String  resolvedNode;       // null if ring empty
    public final boolean wrapped;            // did we use firstEntry()?
    public final String  description;

    LookupTrace(String key, long keyPos, Long resolvedPos,
                String resolvedNode, boolean wrapped, String desc) {
      this.key              = key;
      this.keyPosition      = keyPos;
      this.resolvedPosition = resolvedPos;
      this.resolvedNode     = resolvedNode;
      this.wrapped          = wrapped;
      this.description      = desc;
    }

    @Override public String toString() { return description; }
  }

  // =========================================================================
  //  MAIN — every scenario demonstrated
  // =========================================================================

  public static void main(String[] args) {
    System.out.println("╔══════════════════════════════════════════════════╗");
    System.out.println("║   getNode — ceilingEntry deep dive               ║");
    System.out.println("╚══════════════════════════════════════════════════╝");

    // ── 1. Basic lookup ──────────────────────────────────────────────────
    System.out.println("\n━━━ 1. Basic lookup ━━━");
    GetNodeLookup ring = new GetNodeLookup(150);
    ring.addNode("server-A");
    ring.addNode("server-B");
    ring.addNode("server-C");

    String[] keys = {"user:1001", "user:1002", "order:5500", "session:xyz", "product:99"};
    for (String key : keys) {
      System.out.printf("  %-20s  →  %s%n", key, ring.getNode(key));
    }

    // ── 2. Lookup trace — see the full path ──────────────────────────────
    System.out.println("\n━━━ 2. Lookup trace (what ceilingEntry actually sees) ━━━");
    for (String key : keys) {
      System.out.println("  " + ring.getNodeWithTrace(key));
    }

    // ── 3. Wrap-around case ──────────────────────────────────────────────
    System.out.println("\n━━━ 3. Wrap-around — key position past last node ━━━");
    // Use a tiny ring (3 vnodes) so we can see positions clearly
    GetNodeLookup tinyRing = new GetNodeLookup(3);
    tinyRing.addNode("server-A");
    tinyRing.addNode("server-B");
    tinyRing.addNode("server-C");

    // Print ALL ring positions so we can see the max
    System.out.println("  All positions in tiny ring (sorted):");
    tinyRing.ring.entrySet().forEach(e ->
        System.out.printf("    pos=%-25d  node=%s%n", e.getKey(), e.getValue()));

    System.out.println("\n  Lookup traces:");
    String[] traceKeys = {"user:1001", "alpha", "zzzzzzzzz", "order:9999"};
    for (String k : traceKeys) {
      LookupTrace t = tinyRing.getNodeWithTrace(k);
      System.out.printf("  %-15s → pos %-22d → %-10s  %s%n",
          k, t.keyPosition, t.resolvedNode,
          t.wrapped ? "[WRAPPED]" : "");
    }

    // ── 4. Visual ring trace for a specific key ──────────────────────────
    System.out.println("\n━━━ 4. Visual ring trace ━━━");
    tinyRing.printRingWithKey("user:1001");
    tinyRing.printRingWithKey("zzzzzzzzz");

    // ── 5. Edge case: empty ring ─────────────────────────────────────────
    System.out.println("\n━━━ 5. Edge case: empty ring ━━━");
    GetNodeLookup emptyRing = new GetNodeLookup(150);
    System.out.println("  getNode on empty ring = " + emptyRing.getNode("any-key"));
    System.out.println("  " + emptyRing.getNodeWithTrace("any-key"));

    // ── 6. Edge case: single node ────────────────────────────────────────
    System.out.println("\n━━━ 6. Edge case: single node ━━━");
    GetNodeLookup oneNode = new GetNodeLookup(150);
    oneNode.addNode("server-A");
    String[] singleNodeKeys = {"key:1", "key:2", "key:3", "key:4"};
    for (String k : singleNodeKeys) {
      System.out.printf("  %-10s  →  %s%n", k, oneNode.getNode(k));
    }
    System.out.println("  (All keys must route to server-A — only node in ring)");

    // ── 7. Consistency check — same key always same node ─────────────────
    System.out.println("\n━━━ 7. Consistency: same key always routes to same node ━━━");
    GetNodeLookup r = new GetNodeLookup(150);
    r.addNode("server-A"); r.addNode("server-B"); r.addNode("server-C");

    Random rng = new Random(42);
    boolean allConsistent = true;
    for (int i = 0; i < 1000; i++) {
      String k       = "key:" + rng.nextInt(100_000);
      String first   = r.getNode(k);
      String second  = r.getNode(k);
      String third   = r.getNode(k);
      if (!first.equals(second) || !second.equals(third)) {
        allConsistent = false;
        System.out.printf("  INCONSISTENCY: key=%s  %s / %s / %s%n", k, first, second, third);
      }
    }
    System.out.println("  1000 lookups, each called 3 times: " +
        (allConsistent ? "ALL CONSISTENT ✓" : "INCONSISTENCY FOUND ✗"));

    // ── 8. Replica lookup (getTopN) ──────────────────────────────────────
    System.out.println("\n━━━ 8. Replica lookup — getTopN(key, 3) ━━━");
    for (String key : keys) {
      List<String> replicas = ring.getTopN(key, 3);
      System.out.printf("  %-20s  primary=%-12s  replicas=%s%n",
          key, replicas.get(0), replicas);
    }
  }
}