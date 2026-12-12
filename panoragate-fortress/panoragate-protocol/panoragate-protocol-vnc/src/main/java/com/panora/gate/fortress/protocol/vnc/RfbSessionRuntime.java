package com.panora.gate.fortress.protocol.vnc;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.monitoring.fortress.audit.nativevideo.VncAuditJournal;
import com.panora.gate.fortress.spi.ProtocolAuditSink;
import com.panora.gate.fortress.spi.desktop.*;
import com.shinyhut.vernacular.client.VncSession;
import com.shinyhut.vernacular.protocol.auth.SecurityHandler;
import com.shinyhut.vernacular.protocol.handshaking.Handshaker;
import com.shinyhut.vernacular.protocol.messages.Encoder;
import lombok.extern.slf4j.Slf4j;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** Authenticates on the server, forwards audit-admitted RFB rectangles, never rasterizes pixels. */
@Slf4j
final class RfbSessionRuntime implements DesktopSessionRuntime {
    private final String sessionId;
    private final Long logId, userId;
    private final DesktopLaunchRequest launch;
    private final DesktopClientChannel channel;
    private final DesktopSessionLifecycleListener lifecycle;
    private final VncProperties properties;
    private final VncRuntimeMetrics metrics;
    private final ProtocolAuditSink audit;
    private final VncNativeRecordingService recordings;
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicBoolean errorSent = new AtomicBoolean();
    private final AtomicReference<Throwable> terminalFailure = new AtomicReference<>();
    private final Object delivery = new Object(), acknowledgements = new Object();
    private volatile Socket socket;
    private volatile Encoder target;
    private volatile int width, height;
    private volatile boolean ready;
    private VncAuditJournal journal;
    private VncNativeRecordingService.Job job;
    private long expectedAck, acknowledged, startedNanos;
    private int mouseX, mouseY, buttons;
    private String localClipboard = "";
    private boolean peerExtendedText;
    private volatile boolean auditFailed;

    RfbSessionRuntime(String sessionId, Long logId, Long userId, DesktopLaunchRequest launch,
                      DesktopClientChannel channel, DesktopSessionLifecycleListener lifecycle,
                      VncProperties properties, VncRuntimeMetrics metrics, ProtocolAuditSink audit,
                      VncNativeRecordingService recordings) {
        this.sessionId = sessionId; this.logId = logId; this.userId = userId; this.launch = launch;
        this.channel = channel; this.lifecycle = lifecycle; this.properties = properties;
        this.metrics = metrics; this.audit = audit; this.recordings = recordings;
    }

    static VncSession authenticate(Socket socket, DesktopLaunchRequest launch, VncProperties properties) throws Exception {
        VncSession session = new VncSession(VernacularSessionRuntimeFactory.baseConfig(launch, properties),
                new BufferedInputStream(socket.getInputStream()), socket.getOutputStream());
        SecurityHandler security = new Handshaker().handshake(session);
        session.setMessageEncoder(security.getSessionEncoder(session));
        session.setMessageDecoder(security.getSessionDecoder(session));
        return session;
    }

    @Override public void run() {
        Throwable failure = null; boolean measured = false;
        startedNanos = System.nanoTime();
        try {
            if (stopping.get()) return;
            metrics.sessionOpened(); measured = true;
            control("status", "正在连接 VNC 目标");
            Socket raw = new Socket(); socket = raw;
            // stop() may have run while sending status, before there was a socket to close.
            if (stopping.get()) return;
            raw.setTcpNoDelay(true);
            int timeout = clamp(properties.getConnectTimeoutSeconds(), 1, 600) * 1000;
            raw.connect(new InetSocketAddress(launch.getHost(), launch.getPort()), timeout); raw.setSoTimeout(timeout);
            PolicyVncSocket managed = new PolicyVncSocket(raw, properties.isAllowInsecureNoAuth(), ignored -> { });
            if (stopping.get()) return;
            VncSession session = authenticate(managed, launch, properties);
            target = session.getMessageEncoder();
            target.write(new byte[]{(byte) (properties.isSharedSession() ? 1 : 0)});
            DataInputStream input = new DataInputStream(session.getMessageDecoder().getInputStream());
            width = input.readUnsignedShort(); height = input.readUnsignedShort(); RfbStreamReader.validateDimensions(width, height);
            input.readFully(new byte[16]);
            int nameLength = input.readInt();
            if (nameLength < 0 || nameLength > 1024 * 1024) throw new IOException("Invalid VNC server name length");
            input.skipNBytes(nameLength);
            // Request little-endian BGRX32 so the browser and C decoder share an exact pixel format.
            target.write(new byte[]{0,0,0,0,32,24,0,1,0,(byte)255,0,(byte)255,0,(byte)255,16,8,0,0,0,0});
            int[] encodings = properties.isEnableZlibEncoding()
                    ? new int[]{6,5,2,1,0,-223,-239,-232,-224} : new int[]{5,2,1,0,-223,-239,-232,-224};
            ByteBuffer negotiation = ByteBuffer.allocate(4 + (encodings.length + (extendedEnabled() ? 1 : 0)) * 4);
            negotiation.put((byte)2).put((byte)0).putShort((short)((negotiation.capacity()-4)/4));
            for (int encoding : encodings) negotiation.putInt(encoding);
            if (extendedEnabled()) negotiation.putInt(0xC0A1E5CE);
            target.write(negotiation.array());
            job = recordings.begin(sessionId, userId);
            journal = new VncAuditJournal(job.source(), recordings.maximumSourceBytes(sessionId), width, height,
                    () -> recordings.check(sessionId), this::failAudit);
            synchronized (delivery) { sendReady(); checkedSend(journal.initialRecord()); ready = true; }
            managed.setSoTimeout(0);
            RfbStreamReader reader = new RfbStreamReader(input, width, height);
            requestUpdate(false);
            boolean started = false;
            while (!stopping.get()) {
                int type = input.read();
                if (type < 0) break;
                if (type == 0) {
                    List<byte[]> rectangles = reader.readUpdate();
                    synchronized (delivery) {
                        if (stopping.get()) break;
                        width = reader.width(); height = reader.height();
                        List<byte[]> packets;
                        try { packets = journal.offerFrame(rectangles); }
                        catch (IOException error) { failAudit(error); throw error; }
                        long sequence = ByteBuffer.wrap(packets.get(packets.size()-1)).getLong(8);
                        synchronized (acknowledgements) { expectedAck = sequence; }
                        for (byte[] packet : packets) { checkedSend(packet); metrics.videoSent(0, packet.length); }
                        metrics.videoSent(1, 0);
                    }
                    if (stopping.get()) break;
                    if (!started) { lifecycle.onStarted(this); started = true; }
                    awaitAck();
                    requestUpdate(true);
                } else if (type == 2) { /* Bell has no framebuffer state. */ }
                else if (type == 3) receiveClipboard(input);
                else throw new IOException("Unsupported RFB server message: " + type);
            }
        } catch (Throwable error) {
            if (!stopping.get()) failSession(error);
        } finally {
            ready = false; stopping.set(true); closeSocket();
            sendFailure();
            synchronized (delivery) {
                if (journal != null) {
                    if (auditFailed || terminalFailure.get() != null) journal.beginIncomplete();
                    try { journal.close(); } catch (IOException error) { failAudit(error); }
                }
            }
            failure = terminalFailure.get();
            try {
                if (job != null) recordings.finish(job, auditFailed || journal == null || failure != null);
            } catch (Exception error) { failAudit(error); }
            failure = terminalFailure.get();
            if (failure != null) {
                sendFailure();
                log.warn("VNC RFB 会话失败: {}", sessionId, failure);
            }
            if (measured) metrics.sessionClosed(System.nanoTime() - startedNanos, failure != null || auditFailed);
            lifecycle.onTerminated(this, failure);
        }
    }

    private void awaitAck() throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        synchronized (acknowledgements) {
            while (!stopping.get() && acknowledged < expectedAck) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new IOException("VNC 前端处理画面超时");
                TimeUnit.NANOSECONDS.timedWait(acknowledgements, remaining);
            }
        }
    }
    private void requestUpdate(boolean incremental) throws IOException {
        synchronized (delivery) {
            if (stopping.get()) return;
            target.write(ByteBuffer.allocate(10).put((byte)3).put((byte)(incremental?1:0)).putShort((short)0).putShort((short)0).putShort((short)width).putShort((short)height).array());
        }
    }
    @Override public void dispatch(String messageJson) {
        if (stopping.get()) return;
        try {
            JSONObject message = JSON.parseObject(messageJson); if (message == null) return;
            String type = message.getString("type");
            if ("vnc-ack".equals(type)) {
                synchronized (acknowledgements) {
                    long sequence = message.getLongValue("sequence");
                    if (sequence == expectedAck) { acknowledged = sequence; acknowledgements.notifyAll(); }
                }
                return;
            }
            synchronized (delivery) {
                if (!ready || stopping.get()) return;
                switch (type == null ? "" : type) {
                    case "mouse", "wheel" -> pointer(message, "wheel".equals(type));
                    case "key" -> { int key = VncKeySymMapper.map(message.getString("key"), message.getString("code")); if (key != 0) key(key, "down".equals(message.getString("action"))); }
                    case "text" -> {
                        String text = message.getString("text");
                        if (text != null && text.length() <= maxClipboard()) for (int cp : text.codePoints().toArray()) { int key = VncKeySymMapper.unicodeKeySym(cp); if (key != 0) { key(key, true); key(key, false); } }
                    }
                    case "clipboard" -> uploadClipboard(message);
                    default -> { }
                }
            }
        } catch (IOException error) { if (!stopping.get() || terminalFailure.get() != null) failSession(error); }
        catch (com.panora.gate.fortress.spi.AuditPersistenceException error) { failAudit(error); }
        catch (Exception error) { log.debug("非法 VNC 输入: sessionId={}", sessionId); }
    }
    private void sendInput(byte[] bytes) throws IOException {
        byte[] packet = admit(VncAuditJournal.INPUT, bytes);
        try { checkedSend(packet); }
        catch (Exception error) { throw new IOException("VNC 输入回显转发失败", error); }
        journal.checkFailure();
        if (stopping.get()) throw new IOException("VNC 会话已停止");
        target.write(bytes);
    }

    private byte[] admit(int type, byte[] bytes) throws IOException {
        try { return journal.offer(type, bytes); }
        catch (IOException error) { failAudit(error); throw error; }
    }

    private void failAudit(Throwable error) { auditFailed = true; failSession(error); }
    private void failSession(Throwable error) { terminalFailure.compareAndSet(null, error); stop(); }
    private void sendFailure() {
        Throwable error = terminalFailure.get();
        if (error != null && errorSent.compareAndSet(false, true))
            control("error", VernacularSessionRuntimeFactory.userMessage(error));
    }
    private void key(int key, boolean down) throws IOException {
        sendInput(ByteBuffer.allocate(8).put((byte)4).put((byte)(down?1:0)).putShort((short)0).putInt(key).array());
    }
    private void pointer(JSONObject message, boolean wheel) throws IOException {
        mouseX = clamp(message.getIntValue("x"),0,width-1); mouseY = clamp(message.getIntValue("y"),0,height-1);
        String action = message.getString("action"); int button = message.getIntValue("button");
        if (message.containsKey("buttons")) {
            // DOM uses left/right/middle bits; RFB uses left/middle/right bits.
            int domButtons = message.getIntValue("buttons") & 7;
            buttons = (domButtons & 1) | ((domButtons & 4) >> 1) | ((domButtons & 2) << 1);
        } else if (button >= 0 && button <= 2 && ("down".equals(action) || "up".equals(action))) {
            int bit = 1 << (button == 0 ? 0 : button == 1 ? 1 : 2);
            buttons = "down".equals(action) ? buttons | bit : buttons & ~bit;
        }
        sendPointer(buttons);
        if (wheel) { wheel(message.getDoubleValue("deltaY"),3,4); wheel(message.getDoubleValue("deltaX"),5,6); }
    }
    private void wheel(double delta, int negative, int positive) throws IOException {
        if (!Double.isFinite(delta) || delta == 0) return;
        for (int i=0, count=clamp((int)Math.ceil(Math.abs(delta)/100),1,10);i<count;i++) { sendPointer(buttons | (1 << (delta < 0 ? negative : positive))); sendPointer(buttons); }
    }
    private void sendPointer(int mask) throws IOException {
        sendInput(ByteBuffer.allocate(6).put((byte)5).put((byte)mask).putShort((short)mouseX).putShort((short)mouseY).array());
    }
    private void uploadClipboard(JSONObject message) throws IOException {
        String text = message.getString("text"); if (text == null) return;
        if (!uploadEnabled() || text.length() > maxClipboard()) { auditClipboard("VNC-CLIPBOARD-BLOCKED",text,"本机到远程剪贴板被策略或字符上限禁止"); return; }
        if (!peerExtendedText && !StandardCharsets.ISO_8859_1.newEncoder().canEncode(text)) {
            auditClipboard("VNC-CLIPBOARD-BLOCKED",text,"目标未协商 Unicode 剪贴板");
            control("clipboard-status","目标 VNC 服务未协商扩展剪贴板，无法传送此文本；请启用服务端 Unicode 剪贴板。");
            return;
        }
        auditClipboard("VNC-CLIPBOARD-UPLOAD",text,"同步到远程剪贴板"); localClipboard = text;
        sendClipboard(text);
        if (message.getBooleanValue("paste")) { key(0xffe3,true); try { key(0x76,true); key(0x76,false); } finally { key(0xffe3,false); } }
    }
    private void sendClipboard(String text) throws IOException {
        byte[] bytes;
        if (peerExtendedText) {
            byte[] utf8 = (text + "\0").getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream compressed = new ByteArrayOutputStream();
            try (DeflaterOutputStream zip = new DeflaterOutputStream(compressed)) { zip.write(ByteBuffer.allocate(4).putInt(utf8.length).array()); zip.write(utf8); }
            byte[] payload = compressed.toByteArray();
            bytes = ByteBuffer.allocate(12+payload.length).put((byte)6).put(new byte[3]).putInt(-4-payload.length).putInt(0x10000001).put(payload).array();
        } else {
            byte[] payload=text.getBytes(StandardCharsets.ISO_8859_1);
            bytes=ByteBuffer.allocate(8+payload.length).put((byte)6).put(new byte[3]).putInt(payload.length).put(payload).array();
        }
        // INPUT is mirrored into the replay journal and binary viewer. Never put clipboard bytes there.
        try { checkedSend(admit(VncAuditJournal.CLIPBOARD, ByteBuffer.allocate(4).putInt(text.length()).array())); }
        catch (Exception e) { throw new IOException("VNC clipboard metadata delivery failed",e); }
        target.write(bytes);
    }
    private void receiveClipboard(DataInputStream input) throws Exception {
        input.skipNBytes(3); int length = input.readInt();
        if (length == Integer.MIN_VALUE || Math.abs(length) > 1024*1024) throw new IOException("VNC clipboard payload exceeds limit");
        byte[] bytes=new byte[Math.abs(length)]; input.readFully(bytes);
        synchronized (delivery) {
            if (stopping.get()) return;
            // Clipboard control frames participate in sequencing but are never decoded as graphics.
            byte[] packet;
            // Raw clipboard content must not bypass the download policy through binary graphics.
            packet = admit(VncAuditJournal.CLIPBOARD, ByteBuffer.allocate(4).putInt(length).array());
            checkedSend(packet);
            String text=null;
            if(length>=0) text=new String(bytes,StandardCharsets.ISO_8859_1);
            else if(extendedEnabled() && bytes.length>=4) {
                int flags=ByteBuffer.wrap(bytes).getInt();
                if((flags&0x01000000)!=0) {
                    peerExtendedText=(flags & 1)!=0 && (flags & 0x10000000)!=0;
                    ByteBuffer caps=ByteBuffer.allocate(16).put((byte)6).put(new byte[3]).putInt(-8).putInt(0x1f000001).putInt(maxClipboard()*4+1);
                    target.write(caps.array());
                } else if((flags&0x10000001)==0x10000001 && downloadEnabled()) {
                    try(InflaterInputStream zip=new InflaterInputStream(new ByteArrayInputStream(bytes,4,bytes.length-4))) {
                        byte[] plain=zip.readNBytes(maxClipboard()*4+6);
                        if(plain.length<5||plain.length>maxClipboard()*4+5) throw new IOException("Invalid expanded clipboard");
                        int count=ByteBuffer.wrap(plain).getInt();
                        if(count<1||count!=plain.length-4||plain[plain.length-1]!=0) throw new IOException("Invalid clipboard text length");
                        text=new String(plain,4,count-1,StandardCharsets.UTF_8);
                    }
                } else if((flags&0x08000001)==0x08000001 && downloadEnabled()) {
                    target.write(ByteBuffer.allocate(12).put((byte)6).put(new byte[3]).putInt(-4).putInt(0x02000001).array());
                } else if((flags&0x02000001)==0x02000001 && uploadEnabled()) sendClipboard(localClipboard);
            }
            if(text==null)return;
            if(!downloadEnabled()||text.length()>maxClipboard()) { auditClipboard("VNC-CLIPBOARD-BLOCKED",text,"远程到本机剪贴板被策略或字符上限禁止"); return; }
            auditClipboard("VNC-CLIPBOARD-DOWNLOAD",text,"同步到本机剪贴板");
            JSONObject message=new JSONObject();message.put("type","clipboard");message.put("text",text);channel.sendText(message.toJSONString());
        }
    }
    private void auditClipboard(String protocol,String text,String result) {
        if(!properties.isClipboardAuditEnabled())return;
        String value="[chars="+text.length()+"]";
        if(properties.isClipboardAuditContentEnabled())value=text.substring(0,Math.min(text.length(),clamp(properties.getClipboardAuditMaxChars(),1,maxClipboard())));
        audit.auditCommandWithOffset(userId,sessionId,protocol,value,result,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-startedNanos));
    }
    private void checkedSend(byte[] packet) throws Exception {
        journal.checkFailure();
        if (stopping.get()) throw new IOException("VNC 会话已停止");
        channel.sendBinary(packet);
    }
    private void sendReady() throws Exception {
        JSONObject message=new JSONObject();message.put("type","ready");message.put("transport","rfb");message.put("sessionId",sessionId);message.put("width",width);message.put("height",height);
        message.put("dynamicResolutionEnabled",false);message.put("clipboardEnabled",uploadEnabled() || downloadEnabled());message.put("clipboardUploadEnabled",uploadEnabled());message.put("clipboardDownloadEnabled",downloadEnabled());message.put("clipboardMaxChars",maxClipboard());message.put("fileTransferEnabled",false);
        if(properties.isWatermarkEnabled()){JSONObject watermark=new JSONObject();watermark.put("enabled",true);watermark.put("prefix",properties.getWatermarkPrefix());watermark.put("operator",launch.getWatermarkOperator());watermark.put("target",launch.getWatermarkTarget());watermark.put("session",launch.getWatermarkSession());watermark.put("opacity",properties.getWatermarkOpacity());watermark.put("refreshSeconds",properties.getWatermarkRefreshSeconds());message.put("watermark",watermark);}
        channel.sendText(message.toJSONString());
    }
    private boolean extendedEnabled(){return properties.isExtendedClipboardEnabled() && (uploadEnabled() || downloadEnabled());}
    private boolean uploadEnabled(){return launch.isClipboardUpload() && properties.isClipboardEnabled()&&properties.isClipboardUploadEnabled();}
    private boolean downloadEnabled(){return launch.isClipboardDownload() && properties.isClipboardEnabled()&&properties.isClipboardDownloadEnabled();}
    private int maxClipboard(){return clamp(properties.getClipboardMaxChars(),1,60000);}
    private void control(String type,String value){try{JSONObject message=new JSONObject();message.put("type",type);message.put("message",value);channel.sendText(message.toJSONString());}catch(Exception ignored){}}
    @Override public void stop(){stopping.set(true);closeSocket();synchronized(acknowledgements){acknowledgements.notifyAll();}}
    private void closeSocket(){Socket current=socket;if(current!=null)try{current.close();}catch(IOException ignored){}}
    private static int clamp(int value,int min,int max){return Math.max(min,Math.min(max,value));}
    @Override public String getSessionId(){return sessionId;}
    @Override public Long getLogId(){return logId;}
    @Override public Long getUserId(){return userId;}
    @Override public boolean isStopped(){return stopping.get();}
}
