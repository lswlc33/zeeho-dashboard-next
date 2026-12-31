// Synthetic radio/clock boundaries only. Production sound session is compiled unchanged.
import controller from './coui-controller-boundaries.mjs';
export default {
  ...controller,
  'android/os/ParcelUuid.java': 'package android.os; import java.util.UUID; public class ParcelUuid { private final UUID uuid; public ParcelUuid(UUID value){uuid=value;} public UUID getUuid(){return uuid;} }',
  'android/bluetooth/le/ScanRecord.java': 'package android.bluetooth.le; import java.util.*; import android.os.ParcelUuid; public class ScanRecord { private final String name; private final List<ParcelUuid> services; public ScanRecord(String name){this(name,null);} public ScanRecord(String name,List<ParcelUuid> services){this.name=name;this.services=services;} public String getDeviceName(){return name;} public List<ParcelUuid> getServiceUuids(){return services;} }',
  'android/bluetooth/BluetoothGattCallback.java': `package android.bluetooth;
public class BluetoothGattCallback {
 public void onConnectionStateChange(BluetoothGatt g,int status,int state){}
 public void onServicesDiscovered(BluetoothGatt g,int status){}
 public void onMtuChanged(BluetoothGatt g,int mtu,int status){}
 public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int status){}
 public void onCharacteristicWrite(BluetoothGatt g,BluetoothGattCharacteristic c,int status){}
 public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c){}
 public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] value){}
}`,
  'android/bluetooth/BluetoothGattCharacteristic.java': `package android.bluetooth;
import java.util.*; import android.os.Handler;
public class BluetoothGattCharacteristic {
 public static final int PROPERTY_WRITE=8,PROPERTY_NOTIFY=16,PROPERTY_INDICATE=32,WRITE_TYPE_DEFAULT=2;
 public final UUID uuid; public final int properties; public int writeType; public byte[] value;
 public BluetoothGattCharacteristic(UUID uuid,int properties){this.uuid=uuid;this.properties=properties;}
 public UUID getUuid(){Handler.requireActor();return uuid;}
 public int getProperties(){Handler.requireActor();return properties;}
 public void setWriteType(int value){Handler.requireActor();writeType=value;}
 public byte[] getValue(){return value;}
 public boolean setValue(byte[] bytes){Handler.requireActor();value=bytes.clone();return true;}
 public BluetoothGattDescriptor getDescriptor(UUID uuid){Handler.requireActor();return new BluetoothGattDescriptor(uuid,this);}
}`,
  'android/bluetooth/BluetoothGattDescriptor.java': `package android.bluetooth;
import java.util.*;
public class BluetoothGattDescriptor {
 public static final byte[] ENABLE_NOTIFICATION_VALUE={1,0},ENABLE_INDICATION_VALUE={2,0};
 private final UUID uuid; public byte[] value; public final BluetoothGattCharacteristic characteristic;
 public BluetoothGattDescriptor(UUID uuid,BluetoothGattCharacteristic c){this.uuid=uuid;characteristic=c;}
 public UUID getUuid(){return uuid;} public void setValue(byte[] v){value=v;}
}`,
  'android/bluetooth/BluetoothGattService.java': `package android.bluetooth;
import java.util.*; import android.os.Handler;
public class BluetoothGattService {
 public final UUID uuid; public final List<BluetoothGattCharacteristic> chars=new ArrayList<>();
 public BluetoothGattService(UUID uuid){this.uuid=uuid;}
 public UUID getUuid(){Handler.requireActor();return uuid;}
 public List<BluetoothGattCharacteristic> getCharacteristics(){Handler.requireActor();return chars;}
 public BluetoothGattCharacteristic getCharacteristic(UUID uuid){Handler.requireActor();return chars.stream().filter(c->c.uuid.equals(uuid)).findFirst().orElse(null);}
}`,
  'android/bluetooth/BluetoothGatt.java': `package android.bluetooth;
import java.util.*; import android.os.Handler;
public class BluetoothGatt {
 public static final int GATT_SUCCESS=0; public final BluetoothGattCallback callback; public final Handler handler;
 public final List<BluetoothGattService> services=new ArrayList<>();
 public int writes,discovers,disconnects,closes,mtuRequests; public BluetoothGattCharacteristic subscribed;
 public BluetoothGattDescriptor descriptor;
 public BluetoothGatt(BluetoothGattCallback callback,Handler handler){this.callback=callback;this.handler=handler;}
 public boolean discoverServices(){Handler.requireActor();discovers++;return true;}
 public List<BluetoothGattService> getServices(){Handler.requireActor();return services;}
 public BluetoothGattService getService(UUID uuid){Handler.requireActor();return services.stream().filter(s->s.uuid.equals(uuid)).findFirst().orElse(null);}
 public boolean requestMtu(int value){Handler.requireActor();mtuRequests++;return true;}
 public boolean setCharacteristicNotification(BluetoothGattCharacteristic c,boolean enabled){Handler.requireActor();subscribed=c;return true;}
 public int writeDescriptor(BluetoothGattDescriptor d,byte[] bytes){Handler.requireActor();descriptor=d;return 0;}
 public boolean writeDescriptor(BluetoothGattDescriptor d){return writeDescriptor(d,d.value)==0;}
 public int writeCharacteristic(BluetoothGattCharacteristic c,byte[] bytes,int mode){Handler.requireActor();writes++;return 0;}
 public boolean writeCharacteristic(BluetoothGattCharacteristic c){return writeCharacteristic(c,c.value,c.writeType)==0;}
 public void disconnect(){Handler.requireActor();disconnects++;} public void close(){Handler.requireActor();closes++;}
 public void connected(){callback.onConnectionStateChange(this,0,2);}
 public void discovered(){callback.onServicesDiscovered(this,0);}
}`,
};
