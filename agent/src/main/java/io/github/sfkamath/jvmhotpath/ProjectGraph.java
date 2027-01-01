package io.github.sfkamath.jvmhotpath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/** Build-tool dependency metadata carried into an execution report. */
public final class ProjectGraph {

  private String root;
  private List<Node> nodes;
  private List<Edge> edges;

  public ProjectGraph() {}

  public ProjectGraph(String root, List<Node> nodes, List<Edge> edges) {
    this.root = root;
    this.nodes = copyOf(nodes);
    this.edges = copyOf(edges);
  }

  /* The graph is serialized as-is and shared with whoever built it, so neither side may mutate
   * the other's list after the handover. */
  private static <T> List<T> copyOf(List<T> values) {
    return values == null ? null : List.copyOf(values);
  }

  public String getRoot() {
    return root;
  }

  public void setRoot(String root) {
    this.root = root;
  }

  public List<Node> getNodes() {
    return copyOf(nodes);
  }

  public void setNodes(List<Node> nodes) {
    this.nodes = copyOf(nodes);
  }

  public List<Edge> getEdges() {
    return copyOf(edges);
  }

  public void setEdges(List<Edge> edges) {
    this.edges = copyOf(edges);
  }

  public void write(Path path) throws IOException {
    Path parent = path.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    String json = ReportJson.encodeProjectGraph(this);
    Files.writeString(
        path,
        json,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE);
  }

  public static ProjectGraph read(Path path) throws IOException {
    return ReportJson.readProjectGraph(path);
  }

  public static final class Node {
    private String id;
    private String project;
    private String name;
    private String role;

    public Node() {}

    public Node(String id, String project, String name, String role) {
      this.id = id;
      this.project = project;
      this.name = name;
      this.role = role;
    }

    public String getId() {
      return id;
    }

    public void setId(String id) {
      this.id = id;
    }

    public String getProject() {
      return project;
    }

    public void setProject(String project) {
      this.project = project;
    }

    public String getName() {
      return name;
    }

    public void setName(String name) {
      this.name = name;
    }

    public String getRole() {
      return role;
    }

    public void setRole(String role) {
      this.role = role;
    }
  }

  public static final class Edge {
    private String from;
    private String to;

    public Edge() {}

    public Edge(String from, String to) {
      this.from = from;
      this.to = to;
    }

    public String getFrom() {
      return from;
    }

    public void setFrom(String from) {
      this.from = from;
    }

    public String getTo() {
      return to;
    }

    public void setTo(String to) {
      this.to = to;
    }
  }
}
