package nl.nielspoldervaart.gdmc.common;

import com.sun.net.httpserver.HttpServer;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import nl.nielspoldervaart.gdmc.common.bridge.EndpointDispatcher;
import nl.nielspoldervaart.gdmc.common.utils.Feedback;
import nl.nielspoldervaart.gdmc.common.bridge.EndpointRegistry;
import nl.nielspoldervaart.gdmc.common.mcp.McpHttpHandler;
import nl.nielspoldervaart.gdmc.common.websocket.GdmcWebSocketServer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;

public class GdmcHttpServer {
    private static final Logger LOGGER = LogManager.getLogger();

    private static HttpServer httpServer;
    private static InetSocketAddress httpServerAddress;
    public static MinecraftServer mcServer;

    public static boolean hasHttpServerStarted = false;
    private static boolean isMcpEnabled = false;

    public static int getCurrentHttpPort() {
        return httpServer.getAddress().getPort();
    }

    public static String getCurrentHttpHost() {
        return httpServerAddress.getHostString();
    }

    public static void startServer(String hostAddress, int portNumber) throws IOException {
        startServer(hostAddress, portNumber, true);
    }

    /**
     * @param isMcpEnabled if {@code true}, also serve the MCP endpoint at {@code /mcp}
     */
    public static void startServer(String hostAddress, int portNumber, boolean isMcpEnabled) throws IOException {
        // Create HTTP server on localhost with the host address and port number defined in the config file.
        if (hostAddress == null || hostAddress.equals("localhost")) {
            httpServerAddress = new InetSocketAddress(portNumber);
        } else {
            httpServerAddress = new InetSocketAddress(hostAddress, portNumber);
        }
        httpServer = HttpServer.create(httpServerAddress, 0);
        httpServer.setExecutor(null); // creates a default executor
        GdmcHttpServer.isMcpEnabled = isMcpEnabled;
        createContexts(isMcpEnabled);
        httpServer.start();
        hasHttpServerStarted = true;
    }

    /**
     * Start the WebSocket server. A failure here is logged and returned rather than thrown, so the HTTP
     * server keeps running without it.
     *
     * @return {@code true} if the WebSocket server started
     */
    public static boolean startWebSocketServer(String hostAddress, int portNumber) {
        try {
            GdmcWebSocketServer.startServer(mcServer, hostAddress, portNumber);
            return true;
        } catch (Exception e) {
            LOGGER.error("Unable to start WebSocket server on port {}", portNumber, e);
            return false;
        }
    }

    /**
     * Chat message listing the HTTP address and, when running, the WebSocket and MCP addresses.
     */
    public static MutableComponent serverStartedMessage() {
        String displayHost = getCurrentHttpHost();
        if (displayHost.equals("0.0.0.0") || displayHost.equals("::")) {
            displayHost = "localhost";
        }
        MutableComponent message = Feedback.chatMessage("Server started at ").append(
            Feedback.copyOnClickText(String.format("http://%s:%s/", displayHost, getCurrentHttpPort()))
        );
        if (GdmcWebSocketServer.hasStarted) {
            message.append(", WebSocket at ").append(
                Feedback.copyOnClickText(String.format("ws://%s:%s/", displayHost, GdmcWebSocketServer.getCurrentPort()))
            );
        }
        if (isMcpEnabled) {
            message.append(", MCP at ").append(
                Feedback.copyOnClickText(String.format("http://%s:%s/mcp", displayHost, getCurrentHttpPort()))
            );
        }
        return message;
    }

    public static void stopServer() {
        if (httpServer != null) {
            httpServer.stop(5);
        }
        hasHttpServerStarted = false;
        GdmcWebSocketServer.stopServer();
    }

    private static void createContexts(boolean isMcpEnabled) {
        for (EndpointRegistry.Endpoint endpoint : EndpointRegistry.ENDPOINTS) {
            // Fresh handler per request, run under the lock shared with the WebSocket and MCP transports.
            httpServer.createContext(endpoint.pathPrefix(), exchange -> {
                try {
                    EndpointDispatcher.runExclusively(() -> endpoint.handlerFactory().apply(mcServer).handle(exchange));
                } catch (IOException | RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException(e);
                }
            });
        }
        if (isMcpEnabled) {
            httpServer.createContext("/mcp", new McpHttpHandler(mcServer));
        }
    }
}
