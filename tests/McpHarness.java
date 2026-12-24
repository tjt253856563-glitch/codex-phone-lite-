package app.codexphonelite;

import java.io.IOException;

public final class McpHarness {
    public static void main(String[] args) throws IOException {
        try (Mcp mcp = new Mcp((tool, input, cancelled) -> switch (tool) {
            case "get_current_app" -> Mcp.Reply.ok("package", "app.test.fixture", "window_id", 2);
            case "list_apps" -> Mcp.Reply.ok("apps", J.arr());
            case "screenshot" -> new Mcp.Reply(J.obj("width", 1, "height", 1), "/9j/2Q==", false);
            case "tap" -> Mcp.Reply.fail("USER_DENIED", "Harness represents a declined request.");
            case "wait_for_element" -> {
                try {
                    cancelled.get(3, java.util.concurrent.TimeUnit.SECONDS);
                    yield Mcp.Reply.fail("CLIENT_CANCELLED", "Cancellation reached the fixture.");
                } catch (Exception timeout) {
                    yield Mcp.Reply.fail("EXECUTION_TIMEOUT", "No cancellation arrived.");
                }
            }
            default -> Mcp.Reply.ok("tool", tool);
        })) {
            System.out.println(J.obj("port", mcp.port(), "token", mcp.secret()));
            System.out.flush();
            System.in.read();
        }
    }
}
