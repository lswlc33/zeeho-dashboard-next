// 仅替换 Android 编码器边界；被测选择、重试、释放、drain 均执行完整生产 CastEncoder。
export const encoderBoundaries = {
  'android/media/MediaCodecList.java': String.raw`package android.media;
public class MediaCodecList {
    public static final int REGULAR_CODECS=0;
    public static String preferred="offline-avc";
    public static boolean rejectLookup;
    public static MediaCodecInfo[] candidates=new MediaCodecInfo[0];
    public MediaCodecList(int kind) {}
    public String findEncoderForFormat(MediaFormat format) { if(rejectLookup) throw new IllegalArgumentException("fixture lookup failure"); return preferred; }
    public MediaCodecInfo[] getCodecInfos() { return candidates; }
    public static void reset() { preferred="offline-avc"; rejectLookup=false; candidates=new MediaCodecInfo[0]; }
}`,
  'android/media/MediaCodecInfo.java': String.raw`package android.media;
public class MediaCodecInfo {
    final String name; final boolean hardware;
    public MediaCodecInfo(String name,boolean hardware) { this.name=name; this.hardware=hardware; }
    public boolean isEncoder() { return true; }
    public String[] getSupportedTypes() { return new String[]{"video/avc"}; }
    public String getName() { return name; }
    public boolean isHardwareAccelerated() { return hardware; }
    public static class CodecProfileLevel { public static final int AVCProfileBaseline=1; }
}`,
  'android/media/MediaCodec.java': String.raw`package android.media;
import java.util.*;
public class MediaCodec {
    public static final int CONFIGURE_FLAG_ENCODE=1,INFO_OUTPUT_FORMAT_CHANGED=-2,INFO_TRY_AGAIN_LATER=-1,BUFFER_FLAG_CODEC_CONFIG=2,BUFFER_FLAG_KEY_FRAME=1;
    public static int created;
    public static final List<String> attempts=new ArrayList<>();
    public static final List<MediaCodec> instances=new ArrayList<>();
    public static final Set<String> rejectCreate=new HashSet<>(),rejectConfigure=new HashSet<>(),rejectStart=new HashSet<>(),rejectProfile=new HashSet<>();
    public static volatile boolean rejectDrain;
    public java.nio.ByteBuffer output; public MediaFormat outputFormat=new MediaFormat(); public int syncRequests;
    public final String name; public boolean released,stopped,started; public android.view.Surface surface;
    MediaCodec(String name) { this.name=name; }
    public static MediaCodec createByCodecName(String name)throws java.io.IOException {
        attempts.add(name); created++;
        if(rejectCreate.contains(name))throw new java.io.IOException("fixture create failure");
        MediaCodec codec=new MediaCodec(name);instances.add(codec);return codec;
    }
    public void configure(MediaFormat format,android.view.Surface surface,Object crypto,int flags) {
        if(rejectConfigure.contains(name)||rejectProfile.contains(name)&&format.containsKey(MediaFormat.KEY_PROFILE))throw new IllegalArgumentException("fixture configure failure");
    }
    public void reset() {}
    public android.view.Surface createInputSurface() { return surface=new android.view.Surface(); }
    public void start() { if(rejectStart.contains(name))throw new IllegalArgumentException("fixture start failure");started=true; }
    public void stop() { stopped=true;started=false; }
    public void release() { released=true; }
    public int dequeueOutputBuffer(BufferInfo info,long timeout) {
        try{Thread.sleep(2);}catch(InterruptedException ignored){}
        if(rejectDrain)throw new IllegalArgumentException("fixture drain failure");return INFO_TRY_AGAIN_LATER;
    }
    public java.nio.ByteBuffer getOutputBuffer(int index) { return output==null?null:output.duplicate(); }
    public void releaseOutputBuffer(int index,boolean render) {}
    public MediaFormat getOutputFormat() { return outputFormat; }
    public void setParameters(android.os.Bundle bundle) { syncRequests++; }
    public static void resetFixtures() {
        created=0;attempts.clear();instances.clear();rejectCreate.clear();rejectConfigure.clear();rejectStart.clear();rejectProfile.clear();rejectDrain=false;MediaCodecList.reset();
    }
    public static class BufferInfo { public int flags,size,offset;public long presentationTimeUs; }
}`,
};
