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
    last=""
    for _ in range(6):
        try:
            shell("uiautomator","dump","/sdcard/mell-test-ui.xml")
            raw=adb("exec-out","cat","/sdcard/mell-test-ui.xml")
            start=raw.find("<hierarchy")
            finish=raw.rfind("</hierarchy>")
            if start>=0 and finish>=start:
                return ET.fromstring(raw[start:finish+len("</hierarchy>")])
            last=raw[:300]
        except (ET.ParseError,subprocess.CalledProcessError) as e:
            last=str(e)
        time.sleep(1)
    raise RuntimeError("Could not read stable UI hierarchy: "+last)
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
    start();time.sleep(2)
    for attempt in range(5):
        try:
            find("Выбрать папку",timeout=8,click=True)
            find("Use this folder",timeout=12,click=True)
            find("Allow",timeout=20,click=True)
            find(TITLE,timeout=60)
            return
        except RuntimeError as e:
            print("Folder picker retry:",attempt+1,str(e)[:150],flush=True)
            time.sleep(2)
    raise RuntimeError("Could not reconnect the shared folder")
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
    cmd("ffmpeg","-v","error","-f","lavfi","-i","testsrc2=s=320x240:r=30:d=4","-f","lavfi","-i","anullsrc=r=44100:cl=mono","-t","4","-c:v","libx264","-c:a","aac","-shortest",str(video))
    sha=hashlib.sha256(video.read_bytes()).hexdigest()
    index=tmp/"catalog-a.json"
    index.write_text(json.dumps({"revision":2,"displayMode":0,"folders":["Без папки",GROUP],"clips":[{"id":CLIP_ID,"title":TITLE,"folder":GROUP,"url":"","favorite":True,"sha256":sha}]},ensure_ascii=False),encoding="utf-8")
    shell("mkdir","-p",FOLDER)
    adb("push",str(video),FOLDER+"/"+video.name)
    adb("push",str(index),FOLDER+"/catalog-a.json")
    shell("wm","size","480x960");time.sleep(1)
    adb("install","release/MellMemes-debug.apk")
    reconnect()
    find("⋯",click=True);find("Вид каталога",click=True);find("Крупные обложки",click=True)
    find(TITLE,timeout=20);verify_catalog()
    # Export an actual split and trim from the editor, then inspect output MP4 tracks.
    find(TITLE,click=True);find("Редактор",click=True)
    def seek_fraction(fraction):
        for _ in range(20):
            n=find("Позиция разреза")
            if n.get("enabled")=="true":
                x1,y1,x2,y2=map(int,re.findall(r"\d+",n.attrib["bounds"]))
                x=round(x1+16+(x2-x1-32)*fraction)
                shell("input","tap",str(x),str((y1+y2)//2));time.sleep(.8);return
            time.sleep(.5)
        raise RuntimeError("Editor did not prepare")
    def current_catalog():
        slots=[]
        for file in ("catalog-a.json","catalog-b.json"):
            try:slots.append(json.loads(shell("cat",FOLDER+"/"+file)))
            except (subprocess.CalledProcessError,json.JSONDecodeError):pass
        return max(slots,key=lambda x:x["revision"])
    def check_export(suffixes):
        deadline=time.monotonic()+120
        while time.monotonic()<deadline:
            data=current_catalog()
            records=[next((x for x in data["clips"] if x["title"]==TITLE+suffix),None) for suffix in suffixes]
            if all(records):break
            time.sleep(2)
        else:raise RuntimeError("Edited clips were not saved")
        for record in records:
            assert record["folder"]==GROUP
            output=tmp/(record["id"]+".mp4")
            adb("pull",FOLDER+"/"+output.name,str(output))
            probe=json.loads(cmd("ffprobe","-v","error","-show_streams","-show_format","-of","json",str(output)))
            assert {"video","audio"}.issubset({stream["codec_type"] for stream in probe["streams"]})
            seconds=float(probe["format"]["duration"])
            assert 1.4<=seconds<=2.6,seconds
        assert shell("sha256sum",FOLDER+"/"+CLIP_ID+".mp4").split()[0]==sha
    seek_fraction(.5);find("Разделить в позиции",click=True);check_export([" — часть 1"," — часть 2"])
    print("PASS: split exported two playable audio/video parts, original unchanged.",flush=True)
    find(TITLE,click=True);find("Редактор",click=True)
    seek_fraction(.25);find("Начало = позиция",click=True)
    seek_fraction(.75);find("Конец = позиция",click=True)
    find("Сохранить фрагмент",click=True);check_export([" — фрагмент"])
    print("PASS: trim exported a playable audio/video fragment, original unchanged.",flush=True)
    # In-place reinstall: same signing certificate; persisted access remains.
    adb("install","-r","release/MellMemes-debug.apk");start();find(TITLE);verify_catalog()
    # Real uninstall, check shared bytes, then fresh installation and folder re-grant.
    adb("uninstall",PKG);verify_catalog()
    adb("install","release/MellMemes-debug.apk");reconnect();verify_catalog()
    print("PASS: MP4 bytes, folder, title, favourite and layout survived update and full uninstall/reinstall.",flush=True)
    find_tab(GROUP,"right");find(TITLE)
    find_tab("Избранное","left");find(TITLE)
    print("PASS: folder and favourites tabs show the restored title.")

