package base;

import javax.swing.JOptionPane;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.validator.routines.DomainValidator;
import org.apache.commons.validator.routines.InetAddressValidator;

import burp.BurpExtender;

public class Proxy {

	//Burp默认监听端口：只写了host时使用
	public static final int DEFAULT_PORT = 8080;

	String host = "127.0.0.1";
	int port;

	public Proxy(String proxyStr) {
		if (StringUtils.isEmpty(proxyStr)) {
			return;
		}
		try {
			String text = proxyStr.trim();
			//兼容 http://127.0.0.1:8080/ 这种带scheme和路径的写法
			if (text.contains("://")) {
				text = text.substring(text.indexOf("://") + 3);
			}
			int slash = text.indexOf('/');
			if (slash >= 0) {
				text = text.substring(0, slash);
			}

			String tmp_host;
			String tmp_portStr = null;
			if (text.startsWith("[")) {
				//IPv6写法：[::1]:8080
				int end = text.indexOf(']');
				if (end <= 0) {
					return;
				}
				tmp_host = text.substring(1, end);
				if (text.length() > end + 2 && text.charAt(end + 1) == ':') {
					tmp_portStr = text.substring(end + 2);
				}
			} else if (text.split(":").length == 2) {
				String[] parts = text.split(":");
				tmp_host = parts[0];
				tmp_portStr = parts[1];
			} else {
				//只写了host（或未加方括号的IPv6），端口用默认值
				tmp_host = text;
			}

			int tmp_port = DEFAULT_PORT;
			if (tmp_portStr != null && !tmp_portStr.trim().isEmpty()) {
				tmp_port = Integer.parseInt(tmp_portStr.trim());
			}
			if (tmp_port <= 0 || tmp_port > 65535) {
				return;
			}

			//Burp监听的是通配地址时，本机要用127.0.0.1去连
			tmp_host = normalizeHost(tmp_host.trim());
			if (!isValidIPAddress(tmp_host) && !isValidDomainName(tmp_host) && !"localhost".equalsIgnoreCase(tmp_host)) {
				return;
			}
			host = tmp_host;
			port = tmp_port;
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	// 检查是否是合法的IP地址（含IPv6）
	public static boolean isValidIPAddress(String ipAddress) {
		InetAddressValidator validator = InetAddressValidator.getInstance();
		return validator.isValid(ipAddress);
	}

	/**
	 * Burp监听在通配地址(0.0.0.0 / ::)时，本机要用127.0.0.1去连。
	 * 通配地址不是有效的connect目标，部分系统会抛 BindException: Cannot assign requested address
	 */
	private static String normalizeHost(String host) {
		if ("0.0.0.0".equals(host) || "::".equals(host) || "[::]".equals(host) || "0:0:0:0:0:0:0:0".equals(host)) {
			return "127.0.0.1";
		}
		return host;
	}

	/**
	 * 代理是否可用：端口为0说明没有配置成功
	 */
	public boolean isUsable() {
		return StringUtils.isNotEmpty(host) && port > 0 && port <= 65535;
	}

	// 检查是否是合法的域名
	public static boolean isValidDomainName(String domainName) {
		DomainValidator validator = DomainValidator.getInstance();
		return validator.isValid(domainName);
	}

	/**
	 * 让用户确认Burp代理地址。请求都会通过这个代理发出，方便在Burp中查看请求细节。
	 *
	 * @return 可用的代理；取消或多次输入错误时返回null
	 */
	public static Proxy inputProxy() {
		String lastInput = "127.0.0.1:" + DEFAULT_PORT;
		for (int retry = 0; retry < 3; retry++) {
			String input = JOptionPane.showInputDialog("Confirm Proxy Of Burp", lastInput);
			if (input == null) {//用户取消
				return null;
			}
			lastInput = input;
			Proxy proxy = new Proxy(input);
			if (proxy.isUsable()) {
				return proxy;
			}
			BurpExtender.getStderr().println("[knife] invalid proxy: " + input);
			JOptionPane.showMessageDialog(null, "Proxy Wrong, eg.：127.0.0.1:8080", "Notice", JOptionPane.WARNING_MESSAGE);
		}
		return null;
	}

	public String getHost() {
		return host;
	}

	public void setHost(String host) {
		this.host = host;
	}

	public int getPort() {
		return port;
	}

	public void setPort(int port) {
		this.port = port;
	}

	public String getProxyStr() {
		return host + ":" + port;
	}
}
