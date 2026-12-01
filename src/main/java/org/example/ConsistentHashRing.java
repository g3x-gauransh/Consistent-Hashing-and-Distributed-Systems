package org.example;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Consistent Hash Ring implementation using a TreeMap and virtual nodes.
 *
 * Key ideas:
 *  - The "ring" is conceptually a circle of hash positions [0, 2^63).
 *  - Each physical node is placed at N virtual positions on the ring.
 *  - To route a key, hash it → find the next clockwise node → that's the owner.
 *  - When a node joins/leaves, only ~1/N of keys remap (vs. almost all keys with mod hashing).
 */
public class ConsistentHashRing {

  // The ring: sorted map from hash-position → physical node name
  private final TreeMap<Long, String> ring = new TreeMap<>();

  // How many virtual nodes (replicas) each physical node gets on the ring
  private final int virtualNodes;

  // Track which physical nodes have been added (for removeNode + introspection)
  private final Set<String> physicalNodes = new HashSet<>();

  // SHA-256 instance (reused for performance)
  private final MessageDigest digest;

  // -------------------------------------------------------------------------
  // Construction
  // -------------------------------------------------------------------------

  /**
   * @param virtualNodes Number of virtual positions per physical node.
   *                     150–200 is a good default; higher = more even distribution.
   */
  public ConsistentHashRing(int virtualNodes) {
    this.virtualNodes = virtualNodes;
    try {
      this.digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new RuntimeException("SHA-256 not available", e);
    }
  }

  /** Convenience constructor with a sensible default (150 virtual nodes). */
  public ConsistentHashRing() {
    this(150);
  }

  // -------------------------------------------------------------------------
  // Ring mutations
  // -------------------------------------------------------------------------

  /**
   * Add a physical node to the ring.
   * Creates `virtualNodes` positions, each hashed as "nodeName#i".
   */
  public void addNode(String nodeName) {
    if (physicalNodes.contains(nodeName)) return; // idempotent
    physicalNodes.add(nodeName);
    for (int i = 0; i < virtualNodes; i++) {
      long position = hash(nodeName + "#" + i);
      ring.put(position, nodeName);
    }
  }

  /**
   * Remove a physical node from the ring.
   * Deletes all virtual positions that belong to this node.
   */
  public void removeNode(String nodeName) {
    if (!physicalNodes.contains(nodeName)) return;
    physicalNodes.remove(nodeName);
    for (int i = 0; i < virtualNodes; i++) {
      long position = hash(nodeName + "#" + i);
      ring.remove(position);
    }
  }

  // -------------------------------------------------------------------------
  // Key routing
  // -------------------------------------------------------------------------

  /**
   * Route a key to its owning node.
   *
   * Algorithm:
   *  1. Hash the key to a ring position.
   *  2. Find the first node AT or AFTER that position (ceilingEntry).
   *  3. If none exists, wrap around to the first node (ring minimum).
   *
   * @return The physical node name responsible for this key, or null if ring is empty.
   */
  public String getNode(String key) {
    if (ring.isEmpty()) return null;

    long keyPosition = hash(key);
    Map.Entry<Long, String> entry = ring.ceilingEntry(keyPosition);

    // Wrap around: if keyPosition is past the last node, go to the first
    return (entry != null ? entry : ring.firstEntry()).getValue();
  }

  /**
   * Route a key and also return which ring position it landed on.
   * Useful for debugging and visualising the ring.
   */
  public RouteResult getNodeWithPosition(String key) {
    if (ring.isEmpty()) return null;

    long keyPosition = hash(key);
    Map.Entry<Long, String> entry = ring.ceilingEntry(keyPosition);
    if (entry == null) entry = ring.firstEntry();

    return new RouteResult(key, keyPosition, entry.getKey(), entry.getValue());
  }

  // -------------------------------------------------------------------------
  // Distribution analysis helpers
  // -------------------------------------------------------------------------

  /**
   * Route a list of keys and return a count of how many landed on each node.
   * Use this to verify even distribution.
   */
  public Map<String, Integer> getDistribution(List<String> keys) {
    Map<String, Integer> distribution = new HashMap<>();
    for (String node : physicalNodes) distribution.put(node, 0);

    for (String key : keys) {
      String node = getNode(key);
      if (node != null) distribution.merge(node, 1, Integer::sum);
    }
    return distribution;
  }

  /**
   * Simulate adding a new node and report how many keys got remapped.
   *
   * @param newNode  The node being added.
   * @param keys     The full key set to evaluate.
   * @return         RemapResult with before/after routing and % remapped.
   */
  public RemapResult simulateAddNode(String newNode, List<String> keys) {
    // Snapshot routing before the add
    Map<String, String> before = snapshotRouting(keys);

    addNode(newNode);

    // Routing after the add
    Map<String, String> after = snapshotRouting(keys);

    long remapped = keys.stream()
        .filter(k -> !before.get(k).equals(after.get(k)))
        .count();

    return new RemapResult(before, after, remapped, keys.size());
  }

  /**
   * Simulate removing a node and report how many keys got remapped.
   */
  public RemapResult simulateRemoveNode(String nodeToRemove, List<String> keys) {
    Map<String, String> before = snapshotRouting(keys);
    removeNode(nodeToRemove);
    Map<String, String> after = snapshotRouting(keys);

    long remapped = keys.stream()
        .filter(k -> !before.get(k).equals(after.get(k)))
        .count();

    return new RemapResult(before, after, remapped, keys.size());
  }

  private Map<String, String> snapshotRouting(List<String> keys) {
    Map<String, String> snapshot = new HashMap<>();
    for (String key : keys) snapshot.put(key, getNode(key));
    return snapshot;
  }

  // -------------------------------------------------------------------------
  // Introspection
  // -------------------------------------------------------------------------

  public Set<String> getPhysicalNodes()  { return Collections.unmodifiableSet(physicalNodes); }
  public int         getRingSize()       { return ring.size(); }
  public int         getVirtualNodes()   { return virtualNodes; }

  /** Print a human-readable summary of node positions (first 3 virtual nodes each). */
  public void printRingSummary() {
    System.out.println("=== Consistent Hash Ring ===");
    System.out.printf("Physical nodes : %d%n", physicalNodes.size());
    System.out.printf("Virtual nodes  : %d each%n", virtualNodes);
    System.out.printf("Total positions: %d%n", ring.size());
    System.out.println("Sample positions (first 3 virtual nodes per physical node):");
    for (String node : physicalNodes) {
      System.out.printf("  %s:%n", node);
      for (int i = 0; i < Math.min(3, virtualNodes); i++) {
        long pos = hash(node + "#" + i);
        System.out.printf("    #%d → position %d%n", i, pos);
      }
    }
    System.out.println("============================");
  }

  // -------------------------------------------------------------------------
  // Hashing
  // -------------------------------------------------------------------------

  /**
   * Hash a string to a long using SHA-256.
   * Takes the first 8 bytes of the digest and interprets them as a signed long.
   * This gives a 64-bit hash space — large enough to avoid meaningful collisions.
   */
  private long hash(String input) {
    digest.reset();
    byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
    long result = 0L;
    for (int i = 0; i < 8; i++) {
      result = (result << 8) | (bytes[i] & 0xFFL);
    }
    return result;
  }

  // -------------------------------------------------------------------------
  // Value objects
  // -------------------------------------------------------------------------

  public static class RouteResult {
    public final String key;
    public final long   keyPosition;
    public final long   nodePosition;
    public final String nodeName;

    RouteResult(String key, long keyPosition, long nodePosition, String nodeName) {
      this.key          = key;
      this.keyPosition  = keyPosition;
      this.nodePosition = nodePosition;
      this.nodeName     = nodeName;
    }

    @Override public String toString() {
      return String.format("Key '%s' (pos %d) → node '%s' (pos %d)",
          key, keyPosition, nodeName, nodePosition);
    }
  }

  public static class RemapResult {
    public final Map<String, String> before;
    public final Map<String, String> after;
    public final long remappedCount;
    public final int  totalKeys;

    RemapResult(Map<String, String> before, Map<String, String> after,
                long remappedCount, int totalKeys) {
      this.before        = before;
      this.after         = after;
      this.remappedCount = remappedCount;
      this.totalKeys     = totalKeys;
    }

    public double remappedPercent() {
      return totalKeys == 0 ? 0 : 100.0 * remappedCount / totalKeys;
    }

    @Override public String toString() {
      return String.format("%d / %d keys remapped (%.1f%%)",
          remappedCount, totalKeys, remappedPercent());
    }
  }

  // -------------------------------------------------------------------------
  // Demo main
  // -------------------------------------------------------------------------

  public static void main(String[] args) {
    ConsistentHashRing ring = new ConsistentHashRing(150);

    // --- 1. Basic routing ---
    System.out.println("=== 1. Basic routing ===");
    ring.addNode("server-A");
    ring.addNode("server-B");
    ring.addNode("server-C");
    ring.printRingSummary();

    String[] testKeys = {"user:1001", "user:1002", "order:5500", "session:xyz"};
    for (String key : testKeys) {
      System.out.println(ring.getNodeWithPosition(key));
    }

    // --- 2. Distribution check ---
    System.out.println("\n=== 2. Distribution (10,000 random keys) ===");
    List<String> tenKKeys = new ArrayList<>();
    Random rng = new Random(42);
    for (int i = 0; i < 10_000; i++) {
      tenKKeys.add("key:" + rng.nextLong());
    }

    Map<String, Integer> dist = ring.getDistribution(tenKKeys);
    dist.forEach((node, count) ->
        System.out.printf("  %-12s → %5d keys  (%.1f%%)%n",
            node, count, 100.0 * count / 10_000));

    // Compute standard deviation
    double mean = 10_000.0 / dist.size();
    double variance = dist.values().stream()
        .mapToDouble(c -> Math.pow(c - mean, 2))
        .average().orElse(0);
    System.out.printf("  Std-dev: %.1f (lower is more even)%n", Math.sqrt(variance));

    // --- 3. Add node — remapping impact ---
    System.out.println("\n=== 3. Add server-D (simulate remapping) ===");
    RemapResult addResult = ring.simulateAddNode("server-D", tenKKeys);
    System.out.println("After adding server-D: " + addResult);
    System.out.println("Expected ~25% (1 / 4 nodes)");

    // --- 4. Remove node --- remapping impact ---
    System.out.println("\n=== 4. Remove server-B (simulate remapping) ===");
    RemapResult removeResult = ring.simulateRemoveNode("server-B", tenKKeys);
    System.out.println("After removing server-B: " + removeResult);
    System.out.println("Expected ~33% of remaining keys (those owned by server-B)");

    // --- 5. Virtual node count comparison ---
    System.out.println("\n=== 5. Distribution quality vs virtual node count ===");
    for (int vnodes : new int[]{1, 10, 50, 150, 300}) {
      ConsistentHashRing r = new ConsistentHashRing(vnodes);
      r.addNode("s-A"); r.addNode("s-B"); r.addNode("s-C");
      Map<String, Integer> d = r.getDistribution(tenKKeys);
      double var = d.values().stream()
          .mapToDouble(c -> Math.pow(c - mean, 2))
          .average().orElse(0);
      System.out.printf("  vnodes=%-4d  std-dev=%.1f%n", vnodes, Math.sqrt(var));
    }
  }
}