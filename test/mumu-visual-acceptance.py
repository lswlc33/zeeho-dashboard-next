"""MuMu acceptance driver. Creates only capture artifacts; never reads application private data."""
import argparse,json,re,subprocess,time,xml.etree.ElementTree as ET
from pathlib import Path
ADB='E:/Android/Sdk/platform-tools/adb.exe'
SERIAL='127.0.0.1:16384'
PKG='io.github.lswlc33.zeehocoui.mumuaccept20261208'
ACT=PKG+'/io.github.lswlc33.zeehowebnext.CouiMumuVisualActivity'
OUT=Path('C:/Users/lswlc/AppData/Local/Temp/zeeho-mumu-acceptance')
OUT.mkdir(parents=True,exist_ok=True)
def adb(*args,timeout=35,check=True):
 p=subprocess.run([ADB,'-s',SERIAL,*args],capture_output=True,timeout=timeout)
 if check and p.returncode: raise RuntimeError('ADB failed '+str(args[:3])+' '+p.stderr.decode(errors='replace')[:300])
 return p

def shot(name):
 remote='/sdcard/mumu-visual-'+name
 adb('shell','screencap','-p',remote+'.png')
 adb('pull',remote+'.png',str(OUT/(name+'.png')))
 # MuMu 15 may crash the uiautomator helper during its shutdown; require valid XML output separately.
 adb('shell','uiautomator','dump',remote+'.xml',timeout=25,check=False)
 adb('pull',remote+'.xml',str(OUT/(name+'.xml')))
 root=ET.parse(OUT/(name+'.xml')).getroot()
 nodes=[]
 for n in root.iter('node'):
  t=n.get('text','');desc=n.get('content-desc','')
  if t or desc or n.get('clickable')=='true':nodes.append({k:n.get(k,'') for k in ['text','content-desc','class','bounds','clickable','enabled','selected','scrollable']})
 state=adb('shell','dumpsys','activity','activities').stdout.decode(errors='replace')
 crash=adb('logcat','-b','crash','-d').stdout.decode(errors='replace')
 record={'name':name,'package':PKG,'dimensions':[640,1280],'nodes':nodes,'activityVisible':any(n.get('package')==PKG for n in root.iter('node')),'appCrash':bool(re.search(r'Process: '+re.escape(PKG)+r'[,\s]',crash))}
 (OUT/(name+'.json')).write_text(json.dumps(record,ensure_ascii=False,indent=2),encoding='utf-8')
 print(json.dumps({'capture':name,'texts':[n['text'] for n in nodes if n['text']][:45] if PKG.endswith('mumuaccept20261208') else [n['text'] for n in nodes if n['text'] in ['爱车','我的','车辆设置','位置已隐藏','私有存储读取失败，请重试；原有数据已保留。']],'appCrash':record['appCrash']},ensure_ascii=False),flush=True)
 return nodes

def tap_text(text):
 temp='tap-locator'
 adb('shell','uiautomator','dump','/sdcard/mumu-locator.xml',check=False)
 adb('pull','/sdcard/mumu-locator.xml',str(OUT/(temp+'.xml')))
 root=ET.parse(OUT/(temp+'.xml')).getroot()
 for n in root.iter('node'):
  if n.get('text')==text or n.get('content-desc')==text:
   nums=list(map(int,re.findall(r'\d+',n.get('bounds',''))))
   if len(nums)==4 and nums[3]>nums[1] and nums[2]>nums[0]:
    x=(nums[0]+nums[2])//2;y=(nums[1]+nums[3])//2
    adb('shell','input','tap',str(x),str(y));return
 raise RuntimeError('No visible label '+text)

def launch(route='',scenario='fixture',apple=False):
 adb('logcat','-c')
 args=['shell','am','start','-S','-W','-n',ACT,'--es','scenario',scenario,'--ez','apple',str(apple).lower()]
 if route:args+=['--es','route',route]
 adb(*args,timeout=45);time.sleep(1.4)

def record_navigation(name):
 path='/sdcard/'+name+'.mp4'
 p=subprocess.Popen([ADB,'-s',SERIAL,'shell','screenrecord','--time-limit','20','--bit-rate','3000000',path],stdout=subprocess.PIPE,stderr=subprocess.PIPE)
 time.sleep(.6)
 for label in ['车辆设置','我的','爱车']:
  tap_text(label);time.sleep(.8)
 stdout,stderr=p.communicate(timeout=28)
 if p.returncode:raise RuntimeError(stderr.decode(errors='replace')[:300])
 adb('pull',path,str(OUT/(name+'.mp4')))
 print(json.dumps({'video':name+'.mp4','sequence':['车辆设置','我的','爱车']},ensure_ascii=False))

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('command',choices=['route','tap','capture','tabs','batch','swipe','back']);p.add_argument('--route',default='');p.add_argument('--name',default='capture');p.add_argument('--scenario',default='fixture');p.add_argument('--apple',action='store_true');p.add_argument('--text',default='');p.add_argument('--routes',default='');p.add_argument('--production',action='store_true');a=p.parse_args()
 if a.production:
  PKG='io.github.lswlc33.zeehocoui';ACT=PKG+'/io.github.lswlc33.zeehowebnext.CouiMainActivity'
 if a.command=='route':launch(a.route,a.scenario,a.apple);shot(a.name)
 elif a.command=='tap':tap_text(a.text);time.sleep(1);shot(a.name)
 elif a.command=='capture':shot(a.name)
 elif a.command=='back':adb('shell','input','keyevent','4');time.sleep(.8);shot(a.name)
 elif a.command=='swipe':adb('shell','input','swipe','320','1000','320','350','500');time.sleep(.7);shot(a.name)
 elif a.command=='tabs':launch('',a.scenario,a.apple);record_navigation(a.name)
 elif a.command=='batch':
  for i,r in enumerate(a.routes.split(',')):
   launch(r,a.scenario,a.apple);shot(f'{a.name}-{i:02d}-'+(r.replace('/','_').replace('?','_').replace('=','_') or 'home'))
