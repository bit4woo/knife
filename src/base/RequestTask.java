package base;

import java.net.BindException;
import java.net.MalformedURLException;
import java.net.SocketException;
import java.net.URL;
import java.util.HashMap;

import com.bit4woo.utilbox.burp.HelperPlus;
import com.github.kevinsawicki.http.HttpRequest;
import com.github.kevinsawicki.http.HttpRequest.HttpRequestException;

import burp.BurpExtender;
import burp.IBurpExtenderCallbacks;
import burp.IHttpRequestResponse;
import burp.IHttpService;

public class RequestTask {

	String url;
	RequestType requestType;
	
	static final String userAgentKey = "User-Agent";
	static final String userAgentValue = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:129.0) Gecko/20100101 Firefox/129.0";
	static final String RefererKey = "Referer";

	//连接和读取超时(毫秒)：不设超时的话，个别挂起的请求会一直占着线程和socket，最终耗尽本地端口
	static final int CONNECT_TIMEOUT = 5000;
	static final int READ_TIMEOUT = 10000;
	//本地临时端口暂时耗尽(BindException: Cannot assign requested address)时的重试次数和等待基数(毫秒)
	static final int MAX_RETRY = 3;
	static final long RETRY_INTERVAL = 500L;

	public RequestTask(String url,RequestType requestType) {
		this.url = url;
		this.requestType = requestType;
	}
	
	
	private static HttpRequest configHttpRequest(HttpRequest request,String proxyHost,int proxyPort,HashMap<String,String> headers) {

		if (headers == null) {
			headers = new HashMap<String, String>();
		}

		//所有请求都必须经过Burp代理，方便在Burp中查看请求细节
		request.useProxy(proxyHost, proxyPort);

		//超时控制，避免单个请求长期挂起占着线程和socket
		request.connectTimeout(CONNECT_TIMEOUT);
		request.readTimeout(READ_TIMEOUT);
		
		for (String key:headers.keySet()) {
			String value =headers.get(key); 
			request.header(key, value);
		}
		
		//HTTP header不区分大小写，避免重复设置User-Agent
		if (!containsHeader(headers, userAgentKey)) {
			request.header(userAgentKey, userAgentValue);
		}
		
		//Accept all certificates
		request.trustAllCerts();
		//Accept all hostnames
		request.trustAllHosts();

		return request;
	}

	/**
	 * header名称大小写不敏感判断
	 */
	private static boolean containsHeader(HashMap<String, String> headers, String name) {
		for (String key : headers.keySet()) {
			if (key != null && key.equalsIgnoreCase(name)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 读取并丢弃响应体。
	 * kevinsawicki的code()只取状态行、不消费响应流，底层连接既不归还keep-alive池也不会关闭，
	 * 高并发下会堆积CLOSE_WAIT连接并耗尽本地临时端口（BindException: Cannot assign requested address）。
	 * 读完响应体后连接才能正常释放或复用。
	 */
	private static void consumeResponse(HttpRequest request) {
		try {
			request.body();
		} catch (HttpRequestException e) {
			//204/304等响应没有正文，读取会失败，此时直接断开连接以免泄漏
			closeQuietly(request);
		}
	}

	private static void closeQuietly(HttpRequest request) {
		if (request == null) {
			return;
		}
		try {
			request.disconnect();
		} catch (Exception ignore) {
			//断开失败无需处理
		}
	}

	/**
	 * 是否为本地地址/端口暂时不可用（可重试）的错误
	 */
	private static boolean isLocalAddressUnavailable(Throwable error) {
		Throwable cause = error;
		while (cause != null) {
			if (cause instanceof BindException) {
				return true;
			}
			String message = cause.getMessage();
			if (cause instanceof SocketException && message != null
					&& (message.contains("Cannot assign requested address") || message.contains("Address already in use"))) {
				return true;
			}
			if (cause.getCause() == cause) {
				break;
			}
			cause = cause.getCause();
		}
		return false;
	}

	/**
	 * 异常的最简描述，避免整条异常链刷到Burp控制台
	 */
	private static String briefMessage(Throwable error) {
		if (error == null) {
			return "unknown error";
		}
		Throwable root = error;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		String message = root.getMessage();
		return root.getClass().getSimpleName() + (message == null ? "" : ": " + message);
	}

	/**
	 * URL是否可以作为请求目标：0.0.0.0、:: 这类通配地址不是有效的连接目标
	 */
	private static boolean isRequestableUrl(String url) {
		if (url == null || url.trim().isEmpty()) {
			return false;
		}
		try {
			String host = new URL(url).getHost();
			if (host == null || host.isEmpty()) {
				return false;
			}
			return !("0.0.0.0".equals(host) || "::".equals(host) || "[::]".equals(host));
		} catch (MalformedURLException e) {
			return false;
		}
	}

	/**
	 * 请求发送的公共实现
	 *
	 * @param post        是否使用POST
	 * @param body        请求正文，null表示不带正文
	 * @param contentType 请求的Content-Type，null表示不设置
	 * @return 是否发送成功
	 */
	private static boolean execute(boolean post, String url, String body, String contentType,
			String proxyHost, int proxyPort, HashMap<String, String> headers) {

		Exception lastError = null;
		for (int attempt = 1; attempt <= MAX_RETRY; attempt++) {
			HttpRequest request = null;
			try {
				request = post ? HttpRequest.post(url) : HttpRequest.get(url);
				request = configHttpRequest(request, proxyHost, proxyPort, headers);

				if (contentType != null) {
					request.header("Content-Type", contentType);
				}
				if (body != null) {
					request.send(body);
				}

				int code = request.code();
				consumeResponse(request);
				BurpExtender.getStdout().println("[knife] " + (post ? "POST " : "GET ") + url + " -> " + code);
				return true;
			} catch (HttpRequestException e) {
				lastError = e;
				closeQuietly(request);
				if (!isLocalAddressUnavailable(e) || attempt >= MAX_RETRY) {
					break;
				}
				//本地临时端口暂时耗尽，等待后重试即可恢复
				try {
					Thread.sleep(RETRY_INTERVAL * attempt);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		BurpExtender.getStderr().println("[knife] request failed: " + url + " (" + briefMessage(lastError) + ")");
		return false;
	}

	

	//TODO 使用已有请求的header？尤其是cookie
	public static boolean doGetReq(String url,String proxyHost,int proxyPort,HashMap<String,String> headers) {
		return execute(false, url, null, null, proxyHost, proxyPort, headers);
	}
	

	public static boolean doPostReq(String url,String proxyHost,int proxyPort,HashMap<String,String> headers) 
	{
		return execute(true, url, "test=test", null, proxyHost, proxyPort, headers);
	}

	public static boolean doPostJsonReq(String url,String proxyHost,int proxyPort,HashMap<String,String> headers) 
	{
		return execute(true, url, "{}", "application/json", proxyHost, proxyPort, headers);
	}

	public static boolean doPostXmlReq(String url,String proxyHost,int proxyPort,HashMap<String,String> headers) 
	{
		String body = "<?xml version=\"1.0\" \r\n"
				+ "encoding=\"UTF-8\"?>\r\n"
				+ "<request>\r\n"
				+ "    <name>John</name>\r\n"
				+ "</request>";
		return execute(true, url, body, "application/xml", proxyHost, proxyPort, headers);
	}
	
	/**
	 * 发送请求。header使用独立副本，不修改调用方传入的Map。
	 *
	 * @return 是否发送成功
	 */
	public boolean sendRequest(String proxyHost,int proxyPort,HashMap<String,String> headers) {

		//没有可用的Burp代理就不发请求：必须经过代理才能看到请求细节
		if (proxyHost == null || proxyHost.trim().isEmpty() || proxyPort <= 0 || proxyPort > 65535) {
			BurpExtender.getStderr().println("[knife] burp proxy not configured (" + proxyHost + ":" + proxyPort + "), request skipped");
			return false;
		}

		if (!isRequestableUrl(url)) {
			BurpExtender.getStderr().println("[knife] skip invalid url: " + url);
			return false;
		}

		//多个threadRequester线程共享同一个headers，直接put会在并发下破坏HashMap内部结构
		HashMap<String,String> localHeaders = (headers == null) ? new HashMap<String,String>() : new HashMap<String,String>(headers);
		if (!containsHeader(localHeaders, RefererKey)) {
			localHeaders.put(RefererKey, url);
		}

		boolean sent = false;
		if (requestType == RequestType.GET) {
			sent = doGetReq(url,proxyHost,proxyPort,localHeaders);
		}
		if (requestType == RequestType.POST) {
			sent = doPostReq(url,proxyHost,proxyPort,localHeaders);
		}
		if (requestType == RequestType.JSON) {
			sent = doPostJsonReq(url,proxyHost,proxyPort,localHeaders);
		}
		if (requestType == RequestType.XML) {
			sent = doPostXmlReq(url,proxyHost,proxyPort,localHeaders);
		}
		return sent;
	}

	@Deprecated
	public static void sendRequestWithBurpMethod(String url) {
		URL tmpUrl;
		try {
			tmpUrl = new URL(url);
		} catch (MalformedURLException e) {
			e.printStackTrace();
			return;
		}

		IBurpExtenderCallbacks callbacks = BurpExtender.getCallbacks();

		byte[] req = callbacks.getHelpers().buildHttpRequest(tmpUrl);
		HelperPlus hp = new HelperPlus(callbacks.getHelpers());
		req = hp.addOrUpdateHeader(true, req, "X-sent-by-knife", "X-sent-by-knife");

		int port = tmpUrl.getPort() == -1? tmpUrl.getDefaultPort():tmpUrl.getPort();
		IHttpService service = callbacks.getHelpers().buildHttpService(tmpUrl.getHost(), port, tmpUrl.getProtocol());

		IHttpRequestResponse message = BurpExtender.getCallbacks().makeHttpRequest(service, req);
		message.setComment("Sent by Knife");//在logger中没有显示comment

		byte[] postReq = callbacks.getHelpers().toggleRequestMethod(req);
		IHttpRequestResponse message1 = BurpExtender.getCallbacks().makeHttpRequest(service, postReq);
		message.setComment("Sent by Knife");//在logger中没有显示comment
	}

}
