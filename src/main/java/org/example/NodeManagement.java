package org.example;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Focused demonstration of addNode() and removeNode() in a consistent hash ring.
 *
 * What this file covers:
 *  1. Core addNode / removeNode logic (annotated line-by-line)
 *  2. Edge cases: duplicate add, remove nonexistent, empty ring
 *  3. Observing ring state before and after each mutation
 *  4. Proving that only ~1/N keys remap on each mutation
 */
public class NodeManagement {

  // =========================================================================
  // The Ring
  // =========================================================================

  private final TreeMap<Long, String> ring        = new TreeMap<>();
  private final Set<String>           nodes       = new HashSet<>();
  private final int                   virtualNodes;
  private final MessageDigest         digest;

  public NodeManagement(int virtualNodes) {
    this.virtualNodes = virtualNodes;
    try { this.digest = MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException e) { throw new RuntimeException(e); }
  }

  // =========================================================================
  // addNode — annotated
  // =========================================================================

  /**
   * Add a physical node to the ring.
   *
   * What happens step by step:
   *
   *  1. Guard: if the node already exists, do nothing.
   *            Without this, calling addNode("server-A") twice would double
   *            its virtual positions, giving it 2× the keyspace share.
   *
   *  2. Register the node name in the `nodes` set so we can track it
   *     and later compute the same virtual positions for removal.
   *
   *  3. Loop 0..virtualNodes-1 and for each i:
   *       a. Build a unique string: "server-A#0", "server-A#1", ...
   *       b. Hash it to a Long (ring position).
   *       c. Put it in the TreeMap: position → node name.
   *
   *  After this loop, "server-A" has `virtualNodes` dots on the ring,
   *  spread pseudo-randomly across the full Long range.
   */
  public void addNode(String nodeName) {

    // Step 1 — guard: idempotent, prevent double-registration
    if (nodes.contains(nodeName)) {
      System.out.printf("  [addNode] '%s' already exists — skipped%n", nodeName);
      return;
    }

    // Step 2 — register as a known physical node
    nodes.add(nodeName);

    // Step 3 — place virtualNodes positions on the ring
    for (int i = 0; i < virtualNodes; i++) {

      // "server-A#0", "server-A#1", ... — unique per virtual replica
      String virtualKey = nodeName + "#" + i;

      // SHA-256 → first 8 bytes → Long position on the ring
      long position = hash(virtualKey);

      // Insert into the sorted map: position → physical node name
      // If two virtual keys collide (astronomically unlikely with SHA-256),
      // the later one overwrites — acceptable in practice.
      ring.put(position, nodeName);
    }

    System.out.printf("  [addNode] '%s' added — %d virtual positions placed (ring total: %d)%n",
        nodeName, virtualNodes, ring.size());
  }

  // =========================================================================
  // removeNode — annotated
  // =========================================================================

  /**
   * Remove a physical node from the ring.
   *
   * What happens step by step:
   *
   *  1. Guard: if the node doesn't exist, do nothing.
   *            Removing a nonexistent node is a no-op, not an error —
   *            important for distributed systems where you might receive
   *            duplicate removal events.
   *
   *  2. Deregister from the `nodes` set.
   *
   *  3. Loop 0..virtualNodes-1 and for each i:
   *       a. Recompute the SAME virtual key: "server-A#0", "server-A#1", ...
   *       b. Recompute the SAME hash (deterministic — same input, same output).
   *       c. Remove that position from the TreeMap.
   *
   *  We never stored the positions explicitly — we just recompute them.
   *  This works because hash("server-A#0") always returns the same Long.
   *
   *  Keys that were owned by this node automatically reroute on the next
   *  getNode() call — the TreeMap's ceilingEntry() will skip the removed
   *  positions and land on the next surviving node clockwise.
   */
  public void removeNode(String nodeName) {

    // Step 1 — guard: idempotent, no-op if node isn't registered
    if (!nodes.contains(nodeName)) {
      System.out.printf("  [removeNode] '%s' not found — skipped%n", nodeName);
      return;
    }

    // Step 2 — deregister
    nodes.remove(nodeName);

    // Step 3 — remove all virtual positions (recompute the same hashes)
    for (int i = 0; i < virtualNodes; i++) {
      String virtualKey = nodeName + "#" + i;
      long   position   = hash(virtualKey);
      ring.remove(position);
    }

    System.out.printf("  [removeNode] '%s' removed — %d virtual positions deleted (ring total: %d)%n",
        nodeName, virtualNodes, ring.size());
  }

  // =========================================================================
  // Key routing (unchanged from ConsistentHashRing)
  // =========================================================================

  public String getNode(String key) {
    if (ring.isEmpty()) return null;
    long pos = hash(key);
    Map.Entry<Long, String> entry = ring.ceilingEntry(pos);
    return (entry != null ? entry : ring.firstEntry()).getValue();
  }

  // =========================================================================
  // Observation helpers — see exactly what changes
  // =========================================================================

  /** Snapshot: key → owning node, for a list of keys. */
  public Map<String, String> snapshot(List<String> keys) {
    Map<String, String> map = new LinkedHashMap<>();
    for (String k : keys) map.put(k, getNode(k));
    return map;
  }

  /** Print a before/after diff showing exactly which keys moved. */
  public void printDiff(Map<String, String> before,
                        Map<String, String> after,
                        String operationLabel) {
    long moved = before.keySet().stream()
        .filter(k -> after.containsKey(k) && !before.get(k).equals(after.get(k)))
        .count();

    System.out.printf("%n  --- Diff after %-30s ---%n", operationLabel);
    System.out.printf("  Keys moved: %d / %d  (%.1f%%)%n",
        moved, before.size(), 100.0 * moved / before.size());

    // Show the first 10 that moved
    int shown = 0;
    for (String k : before.keySet()) {
      if (after.containsKey(k) && !before.get(k).equals(after.get(k))) {
        System.out.printf("    %-20s  %s  →  %s%n",
            k, before.get(k), after.get(k));
        if (++shown >= 10) { System.out.println("    ... (truncated)"); break; }
      }
    }
  }

  /** Print per-node key count distribution. */
  public void printDistribution(List<String> keys, String label) {
    Map<String, Long> dist = keys.stream()
        .collect(Collectors.groupingBy(this::getNode, Collectors.counting()));

    System.out.printf("%n  --- Distribution: %-25s ---%n", label);
    dist.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .forEach(e -> System.out.printf("    %-14s %5d keys  (%.1f%%)%n",
            e.getKey(), e.getValue(), 100.0 * e.getValue() / keys.size()));

    double mean = (double) keys.size() / dist.size();
    double stdDev = Math.sqrt(dist.values().stream()
        .mapToDouble(c -> Math.pow(c - mean, 2))
        .average().orElse(0));
    System.out.printf("    std-dev: %.0f  (target: low)%n", stdDev);
  }

  /** Quick ring summary. */
  public void printState(String label) {
    System.out.printf("  [Ring state — %s]  nodes=%s  totalPositions=%d%n",
        label, nodes, ring.size());
  }

  // =========================================================================
  // Hashing
  // =========================================================================

  private long hash(String input) {
    digest.reset();
    byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
    long result = 0L;
    for (int i = 0; i < 8; i++) result = (result << 8) | (bytes[i] & 0xFFL);
    return result;
  }

  // =========================================================================
  // Main — full walkthrough
  // =========================================================================

  public static void main(String[] args) {
    System.out.println("╔══════════════════════════════════════════════════╗");
    System.out.println("║   addNode / removeNode — full walkthrough        ║");
    System.out.println("╚══════════════════════════════════════════════════╝");

    NodeManagement r = new NodeManagement(150);

    // Generate 10,000 test keys once — reused throughout
    List<String> keys = new ArrayList<>();
    Random rng = new Random(99);
    for (int i = 0; i < 10_000; i++) keys.add("key:" + rng.nextInt(1_000_000));

    // ─────────────────────────────────────────────
    // Scenario 1: Building the ring from scratch
    // ─────────────────────────────────────────────
    System.out.println("\n━━━ Scenario 1: Add 3 nodes one by one ━━━");

    r.printState("empty ring");
    r.addNode("server-A");
    r.printState("after server-A");

    r.addNode("server-B");
    r.printState("after server-B");

    r.addNode("server-C");
    r.printState("after server-C");

    r.printDistribution(keys, "3 nodes (A, B, C)");

    // ─────────────────────────────────────────────
    // Scenario 2: Duplicate add (guard test)
    // ─────────────────────────────────────────────
    System.out.println("\n━━━ Scenario 2: Duplicate addNode ━━━");
    r.addNode("server-A");  // should be skipped
    r.printState("after duplicate add attempt");
    // Ring size must still be 450 (3 nodes × 150), not 600

    // ─────────────────────────────────────────────
    // Scenario 3: Adding a 4th node — measure remapping
    // ─────────────────────────────────────────────
    System.out.println("\n━━━ Scenario 3: Scale out — add server-D ━━━");
    Map<String, String> before = r.snapshot(keys);

    r.addNode("server-D");

    Map<String, String> after = r.snapshot(keys);
    r.printDiff(before, after, "addNode(server-D)");
    r.printDistribution(keys, "4 nodes (A, B, C, D)");
    System.out.println("  Expected: ~25% remapped  (keys owned by D's new arcs)");
    System.out.println("  Keys on A, B, C that are NOT in D's arcs: untouched");

    // ─────────────────────────────────────────────
    // Scenario 4: Removing a node — measure remapping
    // ─────────────────────────────────────────────
    System.out.println("\n━━━ Scenario 4: Node failure — remove server-B ━━━");
    before = r.snapshot(keys);

    r.removeNode("server-B");

    after = r.snapshot(keys);
    r.printDiff(before, after, "removeNode(server-B)");
    r.printDistribution(keys, "3 nodes (A, C, D)");
    System.out.println("  Expected: ~25% remapped  (server-B's keys, redistributed to A, C, D)");
    System.out.println("  Keys on A, C, D: completely untouched");

    // ─────────────────────────────────────────────
    // Scenario 5: Remove nonexistent node (guard test)
    // ─────────────────────────────────────────────
    System.out.println("\n━━━ Scenario 5: Remove nonexistent node ━━━");
    r.removeNode("server-Z");  // should be skipped
    r.printState("after no-op remove");

    // ─────────────────────────────────────────────
    // Scenario 6: Drain to empty ring
    // ─────────────────────────────────────────────
    System.out.println("\n━━━ Scenario 6: Remove all nodes ━━━");
    r.removeNode("server-A");
    r.removeNode("server-C");
    r.removeNode("server-D");
    r.printState("empty ring");
    System.out.println("  getNode(\"any-key\") on empty ring = " + r.getNode("any-key"));

    // ─────────────────────────────────────────────
    // Scenario 7: Rejoin after removal (determinism check)
    // ─────────────────────────────────────────────
    System.out.println("\n━━━ Scenario 7: Re-add server-A — positions must be identical ━━━");
    NodeManagement fresh = new NodeManagement(150);
    fresh.addNode("server-A");

    r.addNode("server-A");  // re-add to our ring

    // Both rings should route every key the same way
    long mismatches = keys.stream()
        .filter(k -> !Objects.equals(r.getNode(k), fresh.getNode(k)))
        .count();
    System.out.printf("  Mismatches between re-added ring and fresh ring: %d%n", mismatches);
    System.out.println("  Expected: 0  (hash is deterministic — same positions every time)");
  }
}