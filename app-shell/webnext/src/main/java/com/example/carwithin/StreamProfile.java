package com.example.carwithin;

public record StreamProfile(int width, int height, int fps, int bitrate, int rotation, Scale scale, Codec codec, int jpegQuality, Transport transport) {
    /** Temporary product gate. Set true to restore Ninebot 4.3 UI, preset and saved profiles. Protocol sources stay intact. */
    public static final boolean NINEBOT_JPEG43_ENABLED = true;
    public boolean isAvailable(){return NINEBOT_JPEG43_ENABLED || codec!=Codec.JPEG || transport==Transport.TAILING_TCP;}
    public enum Codec { H264, JPEG }
    public enum Scale { FIT, CROP, STRETCH }
    /** DIRECT sends the private RTP straight to UDP 5012 (five-inch / 4.3-inch). KCP wraps it in
     *  the ikcp conv=3 reliable layer the seven-inch meter requires on the same port. */
    public enum Transport { DIRECT, KCP, TAILING_TCP, ZEEHO_TCP, ZEEHO_SE_PLUS_TCP, ZEEHO_AE2_TCP }
    public StreamProfile(int width,int height,int fps,int bitrate,int rotation,Scale scale) {
        this(width,height,fps,bitrate,rotation,scale,Codec.H264,80,Transport.DIRECT);
    }
    public StreamProfile(int width,int height,int fps,int bitrate,int rotation,Scale scale,Codec codec,int jpegQuality) {
        this(width,height,fps,bitrate,rotation,scale,codec,jpegQuality,Transport.DIRECT);
    }
    public static StreamProfile defaults() {
        return h264(848,480);
    }
    /** Seven-inch iOS capture: 1024×600 Baseline L3.1 carried over KCP (conv=3). Nominal 25 FPS from
     *  the decoder; bitrate still unverified so it keeps the shared 2 Mbps default. */
    public static StreamProfile sevenInch() {
        return new StreamProfile(1024,600,25,2000000,0,Scale.FIT,Codec.H264,80,Transport.KCP);
    }
    private static StreamProfile h264(int width, int height) {
        return new StreamProfile(width,height,20,2000000,0,Scale.FIT);
    }
    public static StreamProfile jpeg43(){return new StreamProfile(480,272,10,1500000,0,Scale.FIT,Codec.JPEG,80);}
    public static StreamProfile tailing43(){return new StreamProfile(480,272,20,1500000,0,Scale.FIT,Codec.JPEG,80,Transport.TAILING_TCP);}
    public static StreamProfile zeeho62(){return new StreamProfile(1024,480,25,2500000,0,Scale.STRETCH,Codec.H264,80,Transport.ZEEHO_TCP);}
    public static StreamProfile zeehoAe5i(){return new StreamProfile(1024,600,25,3750000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_TCP);}
    public static StreamProfile zeehoAe4i(){return new StreamProfile(2048,968,25,8000000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_TCP);}
    public static StreamProfile zeehoAe3(){return new StreamProfile(1600,770,25,6000000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_TCP);}
    public static StreamProfile zeehoSePlus(){return new StreamProfile(800,480,25,2500000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_SE_PLUS_TCP);}
    public static StreamProfile zeehoAe2(){return new StreamProfile(1024,480,25,2500000,0,Scale.FIT,Codec.H264,80,Transport.ZEEHO_AE2_TCP);}
    public boolean isZeeho(){return transport==Transport.ZEEHO_TCP || transport==Transport.ZEEHO_SE_PLUS_TCP || transport==Transport.ZEEHO_AE2_TCP;}
    boolean supportsZeehoHighRate(byte[] configuration) {
        if (transport != Transport.ZEEHO_TCP || configuration == null || configuration.length < 32) return false;
        var fields = java.nio.ByteBuffer.wrap(configuration).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        return fields.getInt(4) == 60 && fields.getInt(8) == 2 && fields.getInt(20) == 6_291_456;
    }
    public StreamProfile withBitrate(int bitrate) {
        return new StreamProfile(width, height, fps, bitrate, rotation, scale, codec, jpegQuality, transport);
    }
    public StreamProfile forZeehoCapture(byte[] configuration, int requestedFps) {
        if (configuration == null || configuration.length < 32 || transport != Transport.ZEEHO_TCP) return this;
        var fields = java.nio.ByteBuffer.wrap(configuration).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int configuredFps = fields.getInt(4);
        int maximumFps = configuredFps >= 5 && configuredFps <= 60 ? configuredFps : 60;
        int rate = Math.min(requestedFps, maximumFps);
        int w = width == 1024 ? fields.getShort(0) & 0xffff : width;
        int h = width == 1024 ? fields.getShort(2) & 0xffff : height;
        if (width != 1024) {
            return new StreamProfile(w, h, rate, bitrate, rotation, scale, codec, jpegQuality, transport);
        }
        int requestedBitrate = fields.getInt(20);
        int negotiatedBitrate = requestedBitrate >= 250000 && requestedBitrate <= 8000000
                ? Math.min(bitrate, requestedBitrate) : bitrate;
        return new StreamProfile(w, h, rate, negotiatedBitrate, rotation, scale, codec, jpegQuality, transport);
    }
    public String label(){return transport==Transport.ZEEHO_TCP?"极核 6.2 寸 H.264 / TCP":transport==Transport.TAILING_TCP?"台铃 4.3 寸 JPEG / TCP":codec==Codec.JPEG?"九号 4.3 寸 JPEG（测试）":transport==Transport.KCP?"九号 7 寸 H.264 / KCP（实验）":"九号 H.264";}
    public String encode(){return width+","+height+","+fps+","+bitrate+","+rotation+","+scale.ordinal()+","+codec.ordinal()+","+jpegQuality+","+transport.ordinal();}
    public static StreamProfile decode(String text) {
        String[] v=text.split(",");
        if(v.length!=6 && v.length!=8 && v.length!=9)throw new IllegalArgumentException("配置字段不完整");
        return new StreamProfile(Integer.parseInt(v[0]),Integer.parseInt(v[1]),Integer.parseInt(v[2]),Integer.parseInt(v[3]),Integer.parseInt(v[4]),Scale.values()[Integer.parseInt(v[5])],v.length>=8?Codec.values()[Integer.parseInt(v[6])]:Codec.H264,v.length>=8?Integer.parseInt(v[7]):80,v.length==9?Transport.values()[Integer.parseInt(v[8])]:Transport.DIRECT);
    }
    public boolean requiresLevel4() {
        return avcLevel()>=40;
    }
    public int avcLevel() {
        int w=(width+15)/16,h=(height+15)/16,mb=w*h;
        if(mb<=1620 && mb*fps<=40500 && w*w<=1620*8 && h*h<=1620*8)return 30;
        if(mb<=3600 && mb*fps<=108000 && w*w<=3600*8 && h*h<=3600*8)return 31;
        return 40;
    }
    public StreamProfile {
        if((transport==Transport.ZEEHO_SE_PLUS_TCP || transport==Transport.ZEEHO_AE2_TCP) && codec!=Codec.H264)
            throw new IllegalArgumentException("极核 TCP 模式需要 H.264");
        if(transport==Transport.ZEEHO_TCP && (codec!=Codec.H264 ||
                !(width==1024 && (height==480 || height==488 || height==600) || width==2048 && height==968 || width==1600 && height==770)))
            throw new IllegalArgumentException("极核 TCP 模式需要预设对应的 H.264 尺寸");
        if(transport==Transport.TAILING_TCP && codec!=Codec.JPEG)throw new IllegalArgumentException("台铃TCP模式仅支持JPEG");
        int maxWidth=transport==Transport.ZEEHO_TCP?2048:1920;
        if(width<64||height<64||width>maxWidth||height>1920||(long)width*height>2073600||width%2!=0||height%2!=0)
            throw new IllegalArgumentException("宽高须为允许范围内的偶数，总像素不超过1920×1080");
        if(fps<5||fps>((transport==Transport.ZEEHO_TCP||transport==Transport.ZEEHO_SE_PLUS_TCP||transport==Transport.ZEEHO_AE2_TCP)?60:30)||bitrate<250000||bitrate>8000000||rotation%90!=0||rotation<0||rotation>270||scale==null||codec==null||transport==null||jpegQuality<30||jpegQuality>95)
            throw new IllegalArgumentException("帧率超出此车型支持范围，码率250–8000kbps，旋转0/90/180/270度");
    }
    /** Output placement in display coordinates, independent of Android so scaling can be tested. */
    public float[] rect(int sourceWidth,int sourceHeight) {
        return rect(sourceWidth, sourceHeight, DisplayArea.FULL);
    }

    public float[] rect(int sourceWidth, int sourceHeight, DisplayArea area) {
        return rect(sourceWidth, sourceHeight, area, scale);
    }

    /** Placement for a source that must use an explicit scale mode instead of the profile default. */
    public float[] rect(int sourceWidth, int sourceHeight, DisplayArea area, Scale mode) {
        if(sourceWidth<=0||sourceHeight<=0)throw new IllegalArgumentException("源尺寸无效");
        int w=rotation%180==0?sourceWidth:sourceHeight,h=rotation%180==0?sourceHeight:sourceWidth;
        int innerWidth = width - area.left() - area.right();
        int innerHeight = height - area.top() - area.bottom();
        if (mode == Scale.STRETCH) return new float[]{area.left(), area.top(), width - area.right(), height - area.bottom()};
        float ratio = mode == Scale.FIT ? Math.min((float) innerWidth / w, (float) innerHeight / h)
                : Math.max((float) innerWidth / w, (float) innerHeight / h);
        float rw = w * ratio, rh = h * ratio;
        float x = area.left() + (innerWidth - rw) / 2, y = area.top() + (innerHeight - rh) / 2;
        return new float[]{x, y, x + rw, y + rh};
    }
}
