package nl.nielspoldervaart.gdmc.common.bridge;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;

/**
 * {@link HttpExchange} that never touches a socket. Lets the WebSocket and MCP transports run the
 * existing endpoint handlers unchanged: the request is supplied up front and the response
 * (status, headers, body bytes) is captured in memory.
 */
public class InProcessHttpExchange extends HttpExchange {

	private static final InetSocketAddress IN_PROCESS_ADDRESS = InetSocketAddress.createUnresolved("in-process", 0);

	private final String requestMethod;
	private final URI requestUri;
	private final Headers requestHeaders;
	private InputStream requestBodyStream;

	private final Headers responseHeaders = new Headers();
	private final ByteArrayOutputStream responseBodyBuffer = new ByteArrayOutputStream();
	private OutputStream responseBodyStream = responseBodyBuffer;
	private int responseStatusCode = -1;

	private final Map<String, Object> attributes = new HashMap<>();

	public InProcessHttpExchange(String requestMethod, URI requestUri, Headers requestHeaders, byte[] requestBody) {
		this.requestMethod = requestMethod.toUpperCase();
		this.requestUri = requestUri;
		this.requestHeaders = requestHeaders;
		this.requestBodyStream = new ByteArrayInputStream(requestBody == null ? new byte[0] : requestBody);
	}

	public byte[] getCapturedResponseBody() {
		return responseBodyBuffer.toByteArray();
	}

	@Override
	public Headers getRequestHeaders() {
		return requestHeaders;
	}

	@Override
	public Headers getResponseHeaders() {
		return responseHeaders;
	}

	@Override
	public URI getRequestURI() {
		return requestUri;
	}

	@Override
	public String getRequestMethod() {
		return requestMethod;
	}

	@Override
	public HttpContext getHttpContext() {
		return null;
	}

	@Override
	public void close() {
		// Nothing to release: all streams are in-memory.
	}

	@Override
	public InputStream getRequestBody() {
		return requestBodyStream;
	}

	@Override
	public OutputStream getResponseBody() {
		return responseBodyStream;
	}

	@Override
	public void sendResponseHeaders(int statusCode, long responseLength) {
		responseStatusCode = statusCode;
	}

	@Override
	public InetSocketAddress getRemoteAddress() {
		return IN_PROCESS_ADDRESS;
	}

	@Override
	public int getResponseCode() {
		return responseStatusCode;
	}

	@Override
	public InetSocketAddress getLocalAddress() {
		return IN_PROCESS_ADDRESS;
	}

	@Override
	public String getProtocol() {
		return "HTTP/1.1";
	}

	@Override
	public Object getAttribute(String name) {
		return attributes.get(name);
	}

	@Override
	public void setAttribute(String name, Object value) {
		attributes.put(name, value);
	}

	@Override
	public void setStreams(InputStream inputStream, OutputStream outputStream) {
		if (inputStream != null) {
			requestBodyStream = inputStream;
		}
		if (outputStream != null) {
			responseBodyStream = outputStream;
		}
	}

	@Override
	public HttpPrincipal getPrincipal() {
		return null;
	}
}
