"""Android emulator smoke test; synthetic media only, no external video sources."""
import hashlib, json, pathlib, re, subprocess, tempfile, time, xml.etree.ElementTree as ET
PKG="com.mellmemes.catalog"
FOLDER="/sdcard/Documents/MellMemes"
CLIP_ID="12345678-1234-4234-8234-123456789abc"
TITLE="Проверка восстановления"
GROUP="Тестовая папка"
def cmd(*args):
    return subprocess.check_output(args,stderr=subprocess.STDOUT,text=True)
def adb(*args): return cmd("adb",*args)
def shell(*args): return adb("shell",*args)
def snapshot():
    shell("uiautomator","dump","/sdcard/mell-test-ui.xml")
    return ET.fromstring(adb("exec-out","cat","/sdcard/mell-test-ui.xml"))
def find(label,timeout=45,click=False):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        root=snapshot()
        for n in root.iter("node"):
            if label.casefold() in [n.get("text","").casefold(),n.get("content-desc","").casefold()]:
                if click:
                    a,b,c,d=map(int,re.findall(r"\d+",n.attrib["bounds"]))
                    shell("input","tap",str((a+c)//2),str((b+d)//2))
                    time.sleep(.6)
                return n
        time.sleep(1)
    raise RuntimeError(f"UI element not found: {label}; screen: {ET.tostring(root,encoding='unicode')[:3500]}")
def find_tab(label, direction):
    for _ in range(7):
        root=snapshot()
        for n in root.iter("node"):
            if n.get("text","").casefold()==label.casefold():
                a,b,c,d=map(int,re.findall(r"\d+",n.attrib["bounds"]))
                if c-a>20:
                    shell("input","tap",str((a+c)//2),str((b+d)//2))
                    time.sleep(.6)
                    return
        bar=next(n for n in root.iter("node") if n.get("class")=="android.widget.HorizontalScrollView")
        a,b,c,d=map(int,re.findall(r"\d+",bar.attrib["bounds"]))
        left,right=str(a+12),str(c-12)
        x1,x2=(right,left) if direction=="right" else (left,right)
        y=str((b+d)//2)
        shell("input","swipe",x1,y,x2,y,"350")
        time.sleep(.6)
    raise RuntimeError(f"Folder tab not visible: {label}")
def start(): shell("am","start","-n",PKG+"/.MainActivity")
def reconnect():
    start()
    find("Выбрать папку",click=True)
    find("Use this folder",click=True)
    find("Allow",click=True)
    find(TITLE,timeout=60)
def verify_catalog():
    a=json.loads(shell("cat",FOLDER+"/catalog-a.json"))
    try:b=json.loads(shell("cat",FOLDER+"/catalog-b.json"))
    except subprocess.CalledProcessError:b={}
    j=max([a,b],key=lambda x:x.get("revision",-1))
    clip=next(v for v in j["clips"] if v["id"]==CLIP_ID)
    assert clip["title"]==TITLE and clip["folder"]==GROUP and clip["favorite"] is True
    assert j["displayMode"]==1
    assert shell("sha256sum",FOLDER+"/"+CLIP_ID+".mp4").split()[0]==sha
with tempfile.TemporaryDirectory() as tmp:
    tmp=pathlib.Path(tmp)
    video=tmp/(CLIP_ID+".mp4")
    cmd("ffmpeg","-v","error","-f","lavfi","-i","color=c=green:s=160x90:r=15:d=1","-f","lavfi","-i","anullsrc=r=44100:cl=mono","-t","1","-c:v","libx264","-c:a","aac","-shortest",str(video))
    sha=hashlib.sha256(video.read_bytes()).hexdigest()
    index=tmp/"catalog-a.json"
    index.write_text(json.dumps({"revision":2,"displayMode":0,"folders":["Без папки",GROUP],"clips":[{"id":CLIP_ID,"title":TITLE,"folder":GROUP,"url":"","favorite":True,"sha256":sha}]},ensure_ascii=False),encoding="utf-8")
    shell("mkdir","-p",FOLDER)
    adb("push",str(video),FOLDER+"/"+video.name)
    adb("push",str(index),FOLDER+"/catalog-a.json")
    adb("install","release/MellMemes-debug.apk")
    reconnect()
    find("⋯",click=True);find("Вид каталога",click=True);find("Крупные обложки",click=True)
    find(TITLE,timeout=20);verify_catalog()
    # In-place reinstall: same signing certificate; persisted access remains.
    adb("install","-r","release/MellMemes-debug.apk");start();find(TITLE);verify_catalog()
    # Real uninstall, check shared bytes, then fresh installation and folder re-grant.
    adb("uninstall",PKG);verify_catalog()
    adb("install","release/MellMemes-debug.apk");reconnect();verify_catalog()
    print("PASS: MP4 bytes, folder, title, favourite and layout survived update and full uninstall/reinstall.",flush=True)
    find_tab(GROUP,"right");find(TITLE)
    find_tab("Избранное","left");find(TITLE)
    print("PASS: folder and favourites tabs show the restored title.")
