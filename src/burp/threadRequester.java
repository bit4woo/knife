package burp;

import java.util.HashMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import base.RequestTask;

public class threadRequester extends Thread {
	private final BlockingQueue<RequestTask> inputQueue;
	private String proxyHost;
	private int proxyPort;
	private HashMap<String,String> headers;

	public threadRequester(BlockingQueue<RequestTask> inputQueue,String proxyHost,int proxyPort,HashMap<String,String> headers,int threadNo) {
		this.inputQueue = inputQueue;
		this.proxyHost = proxyHost;
		this.proxyPort = proxyPort;
		this.headers = headers;
		this.setName(this.getClass().getName()+threadNo);
		this.setDaemon(true);
	}

	@Override
	public void run() {
		while (true) {
			RequestTask task;
			try {
				//isEmpty()+take()有竞态：队列被其他线程取空后take()会永久阻塞，线程和它占用的资源就泄漏了。
				//这里用带超时的poll，队列空了就正常退出。
				task = inputQueue.poll(1, TimeUnit.SECONDS);
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				break;
			}
			if (task == null) {
				break;
			}
			try {
				task.sendRequest(proxyHost, proxyPort, headers);
			} catch (Exception error) {
				//单个请求失败不影响其他请求，也不再打印超长堆栈
				BurpExtender.getStderr().println("[knife] " + getName() + " send failed: " + error.getMessage());
			}
		}
	}

	public static void main(String[] args) {

	}

}
