package com.panora.gate.fortress.spi.desktop;

/** RDP 原生桥接所需的最小启动参数，凭据只在服务端进程间传递。 */
public final class DesktopLaunchRequest {

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String domain;
    private final int width;
    private final int height;
    private final boolean clipboardUpload, clipboardDownload;
    private final String transferDirectory;
    private final String transferDriveName;
    private final String watermarkOperator;
    private final String watermarkTarget;
    private final String watermarkSession;

    public DesktopLaunchRequest(String host, int port, String username, String password,
                                String domain, int width, int height) {
        this(host, port, username, password, domain, width, height,
                null, null, null, null, null);
    }

    public DesktopLaunchRequest(String host, int port, String username, String password,
                                String domain, int width, int height,
                                String transferDirectory, String transferDriveName,
                                String watermarkOperator, String watermarkTarget,
                                String watermarkSession) {
        this(host,port,username,password,domain,width,height,transferDirectory,transferDriveName,
                watermarkOperator,watermarkTarget,watermarkSession,false,false);
    }

    public DesktopLaunchRequest(String host, int port, String username, String password,
                                String domain, int width, int height, String transferDirectory, String transferDriveName,
                                String watermarkOperator, String watermarkTarget, String watermarkSession,
                                boolean clipboardUpload, boolean clipboardDownload) {
        this.clipboardUpload = clipboardUpload;
        this.clipboardDownload = clipboardDownload;
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.domain = domain;
        this.width = width;
        this.height = height;
        this.transferDirectory = transferDirectory;
        this.transferDriveName = transferDriveName;
        this.watermarkOperator = watermarkOperator;
        this.watermarkTarget = watermarkTarget;
        this.watermarkSession = watermarkSession;
    }

    public boolean isClipboardUpload() { return clipboardUpload; }
    public boolean isClipboardDownload() { return clipboardDownload; }
    public String getHost() { return host; }
    public int getPort() { return port; }
    public String getUsername() { return username; }
    public String getPassword() { return password; }
    public String getDomain() { return domain; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public String getTransferDirectory() { return transferDirectory; }
    public String getTransferDriveName() { return transferDriveName; }
    public String getWatermarkOperator() { return watermarkOperator; }
    public String getWatermarkTarget() { return watermarkTarget; }
    public String getWatermarkSession() { return watermarkSession; }
}
