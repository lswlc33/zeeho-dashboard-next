package io.github.lswlc33.zeehowebnext;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.json.JSONObject;

/** Synthetic sensor identifiers and values only; production codec, decoder and policy compile unchanged. */
public final class CouiTireContract {
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }
    static byte[] payload(String text) { return InductiveKeyCodec.bytesField(9, text.getBytes(StandardCharsets.US_ASCII)); }
    static JSONObject decode(String text) { return InductiveKeyTelemetry.decode(0xfd, payload(text)); }
    static JSONObject data(String text) { return decode(text).optJSONObject("telemetry"); }
    static final String VALID = "{\"sensor220\":245.5,-12,\"sensor330\":255.5,0}";
    static final String[] KEYS = {"tireKpaA", "tireTempCA", "tireKpaB", "tireTempCB"};
    static void reading(JSONObject data, double... values) {
        for (int i=0;i<KEYS.length;i++) check(data.optDouble(KEYS[i], Double.NaN)==values[i], "decoded " + KEYS[i]);
    }
    static void rejected(String text) {
        JSONObject result=decode(text);
        check(result.optJSONObject("telemetry").length()==0, "malformed tire payload rejected");
        check(!result.toString().contains("sensor"), "opaque identifiers absent from diagnostics");
    }
    static void decoder() {
        reading(data(VALID),245.5,-12,255.5,0);
        reading(data("{\"front123\":100,-50,\"rear234\":400,150}"),100,-50,400,150);
        reading(data(" { \"12:34:56:78:90:AB\" : 2.455e2, +23.5, \"AB-CD-EF-12-34-56\" : 255.5, -1.5 } "),245.5,23.5,255.5,-1.5);
        reading(data("{\"sensor220\":245.5,140,\"sensor330\":255.5,25}"),245.5,140,255.5,25);
        for (String invalid:new String[]{"", "{}", "garbage 220 240", VALID+"x", VALID.substring(0,VALID.length()-1),
            "{\"sensorA\":245,23}", "{\"sensorA\":245,23,\"sensorB\":255}",
            "{\"sensorA\":245,23,\"sensorB\":255,25,\"sensorC\":250,25}",
            "{\"sensorA\":245,23,\"sensorA\":255,25}",
            "{\"sensorA\":NaN,23,\"sensorB\":255,25}", "{\"sensorA\":245,Infinity,\"sensorB\":255,25}",
            "{\"sensorA\":245,23,\"sensorB\":1e999,25}", "{\"sensorA\":245..5,23,\"sensorB\":255,25}",
            "{\"sensorA\":245e,23,\"sensorB\":255,25}", "{\"sensorA\":\"245\",23,\"sensorB\":255,25}"}) rejected(invalid);
        JSONObject frontPressureOut = data("{\"sensorA\":99,23,\"sensorB\":255,25}");
        check(frontPressureOut.length()==3 && !frontPressureOut.has("tireKpaA") && frontPressureOut.optDouble("tireKpaB",Double.NaN)==255,"bad front pressure does not suppress rear");
        JSONObject rearPressureOut = data("{\"sensorA\":245,23,\"sensorB\":99,25}");
        check(rearPressureOut.length()==3 && !rearPressureOut.has("tireKpaB") && rearPressureOut.optDouble("tireKpaA",Double.NaN)==245,"bad rear pressure does not suppress front");
        JSONObject frontTempOut = data("{\"sensorA\":245,-51,\"sensorB\":255,25}");
        check(frontTempOut.length()==3 && !frontTempOut.has("tireTempCA") && frontTempOut.optDouble("tireKpaA",Double.NaN)==245,"bad front temperature does not suppress pressure");
        JSONObject rearTempOut = data("{\"sensorA\":245,23,\"sensorB\":255,151}");
        check(rearTempOut.length()==3 && !rearTempOut.has("tireTempCB") && rearTempOut.optDouble("tireKpaB",Double.NaN)==255,"bad rear temperature does not suppress pressure");
        byte[] valid=payload(VALID);
        check(InductiveKeyTelemetry.decode(0xfd,java.util.Arrays.copyOf(valid,valid.length-1)).optJSONObject("telemetry").length()==0,"truncated protobuf rejected");
        check(InductiveKeyTelemetry.decode(0xfd,InductiveKeyCodec.join(valid,valid)).optJSONObject("telemetry").length()==0,"duplicate field9 rejected");
        JSONObject wrong=InductiveKeyTelemetry.decode(0xfd,InductiveKeyCodec.intField(9,245));
        check(wrong.optJSONObject("telemetry").length()==0,"wire0 cannot become a tire record");
        check(wrong.optJSONObject("fields").optJSONObject("field9").optString("reason").equals("wrong_wire"),"wire mismatch diagnosed");
        JSONObject result=decode(VALID), meta=result.optJSONObject("fields").optJSONObject("field9");
        check(meta.optString("digest").startsWith("sha256:"),"bytes remain redacted with digest");
        check(!result.toString().contains("sensor220") && !result.toString().contains("sensor330"),"sensor identifiers never exported");
        check(data("{\"sensorA\":245,23,\"sensorB\":255,25}").length()==4,"exactly four tire metrics");
        // Preserve wire0 numeric guards while repairing wire2. FD SOC uses uint/raw range validation.
        check(InductiveKeyTelemetry.decode(0xfd,InductiveKeyCodec.bytesField(2,new byte[]{1})).optJSONObject("telemetry").length()==0,"bytes cannot become numeric SOC");
        check(InductiveKeyTelemetry.decode(0xfd,InductiveKeyCodec.intField(2,200)).optJSONObject("telemetry").optDouble("socPercent",-1)==100,"numeric SOC unaffected");
        check(InductiveKeyTelemetry.decode(0xfd,InductiveKeyCodec.intField(2,201)).optJSONObject("telemetry").length()==0,"SOC out of range still rejected");
        check(InductiveKeyTelemetry.decode(0xf3,new byte[]{48,(byte)255,(byte)255,(byte)255,(byte)255,15}).optJSONObject("telemetry").optDouble("lightRaw",-1)==4294967295.0,"uint32 maximum remains unsigned");
        byte[] uintOverflow={48,(byte)128,(byte)128,(byte)128,(byte)128,16};
        check(InductiveKeyTelemetry.decode(0xf3,uintOverflow).optJSONObject("telemetry").length()==0,"uint32 overflow rejected");
    }
    static JSONObject state(JSONObject data, long at) {
        JSONObject times=new JSONObject(); for(String key:KEYS) times.put(key,at);
        return new JSONObject().put("connected",true).put("authenticated",true).put("authorizationFresh",true)
            .put("telemetryRunning",true).put("dashRunning",true).put("telemetry",data).put("telemetryTimes",times);
    }
    static void metric(JSONObject state,String key,long now,Double expected,String message) {
        check(Objects.equals(CouiGaugePolicy.metric(state,key,now),expected),message+" "+key);
    }
    static void policy() {
        long at=100_000; JSONObject state=state(data(VALID),at);
        double[] expected={245.5,-12,255.5,0};
        for(int i=0;i<KEYS.length;i++) {
            String key=KEYS[i];
            metric(state,key,at,expected[i],"fresh");
            metric(state,key,at+7000,expected[i],"survives observed seven-second reporting interval");
            metric(state,key,at+15000,expected[i],"inclusive tire freshness boundary");
            metric(state,key,at+15001,null,"expired"); metric(state,key,at-1,null,"future");
            for(String gate:new String[]{"connected","authenticated","authorizationFresh","telemetryRunning"}) {
                state.put(gate,false);metric(state,key,at,null,"invalid "+gate);state.put(gate,true);
            }
            for(Object timestamp:new Object[]{0,"100000",JSONObject.NULL}) {
                state.optJSONObject("telemetryTimes").put(key,timestamp);metric(state,key,at,null,"invalid timestamp");
            }
            state.optJSONObject("telemetryTimes").put(key,at);
        }
        state.optJSONObject("telemetryTimes").put("tireKpaA",at+15001).put("tireTempCA",at+15001);
        metric(state,"tireKpaA",at+15001,245.5,"fresh front");
        metric(state,"tireKpaB",at+15001,null,"front cannot revive rear");
        metric(state,"tireTempCB",at+15001,null,"front cannot revive rear temperature");
        state.optJSONObject("telemetry").put("speedKph",45).put("lightRaw",8).put("tempC",20);
        state.optJSONObject("telemetryTimes").put("speedKph",at).put("lightRaw",at).put("tempC",at);
        for(String key:new String[]{"speedKph","lightRaw","tempC"}) metric(state,key,at+5001,null,"other metrics retain five-second freshness");
        for(String key:KEYS) {
            for(Object invalid:new Object[]{"245",JSONObject.NULL,-51,401}) {
                state.optJSONObject("telemetry").put(key,invalid);state.optJSONObject("telemetryTimes").put(key,at);
                metric(state,key,at,null,"invalid sample");
            }
        }
    }
    public static void main(String[] args) {
        decoder();policy();System.out.println("CouiTireContract PASS: "+checks+" checks (synthetic production decoder/policy; vehicle unverified)");
    }
}
