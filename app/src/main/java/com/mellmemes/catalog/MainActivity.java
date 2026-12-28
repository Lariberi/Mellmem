package com.mellmemes.catalog;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.*;
import android.util.AtomicFile;
import android.util.LruCache;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    static final int BG=0xff11131b, PANEL=0xff1d202b, MUTED=0xffa4acbf, WHITE=0xfff3f5fa, ACCENT=0xffc5f36d;
    static final String NONE="Без папки", ALL="Все", FAVORITES="Избранное", OFFLINE="Офлайн";
    static final int PICK_VIDEO=101, PICK_CATALOG=102;
    static final long MAX_VIDEO=80L*1024*1024, MAX_CATALOG=2L*1024*1024;
    final ArrayList<Clip> clips=new ArrayList<>(), filtered=new ArrayList<>();
    final LinkedHashSet<String> folders=new LinkedHashSet<>();
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final ExecutorService thumbs=Executors.newFixedThreadPool(2);
    final LruCache<String,Bitmap> images=new LruCache<String,Bitmap>(4*1024*1024){
        @Override protected int sizeOf(String k,Bitmap b){return b.getByteCount();}
    };
    final Set<String> thumbnailPending=Collections.synchronizedSet(new HashSet<>());
    final Set<String> thumbnailFailed=Collections.synchronizedSet(new HashSet<>());
    String current=ALL, query="";
    EditText search;
    TextView summary, emptyTitle, emptyTip;
    LinearLayout tabs, empty;
    ListView list;
    ClipAdapter adapter;
    File directory;
    AtomicFile index;
    boolean busy, destroyed;
    volatile boolean cancelled;
    String importFolder=NONE;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        directory=new File(getFilesDir(),"clips"); directory.mkdirs();
        index=new AtomicFile(new File(getFilesDir(),"catalog.json"));
        folders.add(NONE); load();
        File[] tmp=directory.listFiles((d,n)->n.endsWith(".part"));
        if(tmp!=null) for(File f:tmp) f.delete();
        build(); refresh();
    }
    int dp(float x){return Math.round(x*getResources().getDisplayMetrics().density);}
    GradientDrawable bg(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    TextView label(String t,int size,int color){
        TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(color);v.setGravity(Gravity.CENTER_VERTICAL);return v;
    }
    TextView bold(String t,int size,int color){TextView v=label(t,size,color);v.setTypeface(android.graphics.Typeface.DEFAULT,Typeface.BOLD);return v;}
    LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    TextView button(String t,boolean primary,Runnable action){
        TextView v=bold(t,14,primary?BG:WHITE);v.setGravity(Gravity.CENTER);v.setPadding(dp(13),dp(10),dp(13),dp(10));v.setMinHeight(dp(44));v.setBackground(bg(primary?ACCENT:PANEL,13));
        v.setOnClickListener(w->action.run());return v;
    }
    void gap(LinearLayout l,int height){l.addView(new View(this),new LinearLayout.LayoutParams(1,dp(height)));}
    void addWeighted(LinearLayout l,View v){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.setMargins(0,0,dp(8),0);l.addView(v,p);}
    void build(){
        LinearLayout root=column(); root.setBackgroundColor(BG);root.setPadding(dp(18),dp(12),dp(18),dp(12));
        LinearLayout headline=row();LinearLayout brand=column();
        brand.addView(bold("MELL MEMES",29,WHITE));
        summary=label("",13,MUTED);brand.addView(summary);
        headline.addView(brand,new LinearLayout.LayoutParams(0,-2,1));
        headline.addView(button("+ Добавить",true,this::addMenu));root.addView(headline);gap(root,16);
        search=new EditText(this);search.setSingleLine(true);search.setTextSize(15);search.setTextColor(WHITE);search.setHintTextColor(MUTED);search.setHint("Поиск по названию реплики");
        search.setPadding(dp(15),dp(10),dp(15),dp(10));search.setBackground(bg(PANEL,13));search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        root.addView(search,new LinearLayout.LayoutParams(-1,dp(48)));
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int c,int a){}
            public void onTextChanged(CharSequence s,int st,int before,int count){query=s.toString();filter();}
            public void afterTextChanged(Editable e){}
        });
        search.setOnEditorActionListener((v,a,event)->{((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(v.getWindowToken(),0);v.clearFocus();return true;});
        gap(root,12);
        HorizontalScrollView h=new HorizontalScrollView(this);h.setHorizontalScrollBarEnabled(false);
        tabs=row();h.addView(tabs);root.addView(h);gap(root,10);
        LinearLayout actions=row();addWeighted(actions,button("+ Папка",false,this::newFolder));addWeighted(actions,button("Скачать все",false,this::downloadAll));actions.addView(button("⋯",false,this::settingsMenu));root.addView(actions);gap(root,12);
        FrameLayout content=new FrameLayout(this);
        list=new ListView(this);list.setDivider(null);list.setCacheColorHint(BG);list.setSelector(android.R.color.transparent);list.setClipToPadding(false);list.setPadding(0,0,0,dp(6));adapter=new ClipAdapter();list.setAdapter(adapter);
        list.setOnItemClickListener((p,v,pos,id)->openClip(filtered.get(pos)));
        content.addView(list,new FrameLayout.LayoutParams(-1,-1));
        empty=column();empty.setGravity(Gravity.CENTER);empty.setPadding(dp(24),dp(16),dp(24),dp(16));
        emptyTitle=bold("Здесь будут мемы",23,WHITE);emptyTitle.setGravity(Gravity.CENTER);empty.addView(emptyTitle);
        gap(empty,8);emptyTip=label("",15,MUTED);emptyTip.setGravity(Gravity.CENTER);empty.addView(emptyTip);
        gap(empty,18);empty.addView(button("Добавить ролики",true,this::addMenu));content.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        root.setFocusableInTouchMode(true);setContentView(root);root.requestFocus();
    }
    File file(Clip c){return new File(directory,c.id+".mp4");}
    boolean downloaded(Clip c){return file(c).isFile();}
    void load(){
        if(!index.getBaseFile().exists() && !new File(index.getBaseFile()+".bak").exists())return;
        try(InputStream in=index.openRead()){
            JSONObject j=new JSONObject(read(in,MAX_CATALOG));
            JSONArray f=j.optJSONArray("folders");if(f!=null)for(int i=0;i<f.length();i++)folders.add(f.getString(i));
            JSONArray a=j.getJSONArray("clips");for(int i=0;i<a.length();i++){Clip c=Clip.fromStorage(a.getJSONObject(i));clips.add(c);folders.add(c.folder);}
        }catch(Exception e){toast("Не удалось прочитать каталог");}
    }
    void save(){
        FileOutputStream out=null;
        try{
            JSONArray a=new JSONArray();for(Clip c:clips)a.put(c.toJson());
            JSONObject j=new JSONObject().put("folders",new JSONArray(folders)).put("clips",a);
            out=index.startWrite();out.write(j.toString().getBytes(StandardCharsets.UTF_8));index.finishWrite(out);
        }catch(Exception e){if(out!=null)index.failWrite(out);toast("Не удалось сохранить каталог");}
    }
    void refresh(){
        tabs.removeAllViews();
        ArrayList<String> t=new ArrayList<>(Arrays.asList(ALL,FAVORITES,OFFLINE));t.addAll(folders);
        for(String s:t){TextView chip=button(s,s.equals(current),()->{current=s;refresh();});LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.setMargins(0,0,dp(8),0);tabs.addView(chip,p);}
        long bytes=0;int local=0;for(Clip c:clips)if(downloaded(c)){local++;bytes+=file(c).length();}
        summary.setText(clips.size()+" видео  ·  "+local+" офлайн  ·  "+formatBytes(bytes));filter();
    }
    void filter(){
        if(adapter==null)return;filtered.clear();
        String q=query.toLowerCase(Locale.ROOT).trim();
        for(Clip c:clips){
            boolean matches=current.equals(ALL)||current.equals(FAVORITES)&&c.favorite||current.equals(OFFLINE)&&downloaded(c)||current.equals(c.folder);
            if(matches&&(c.title+" "+c.folder).toLowerCase(Locale.ROOT).contains(q))filtered.add(c);
        }
        adapter.notifyDataSetChanged();
        list.setVisibility(filtered.isEmpty()?View.GONE:View.VISIBLE);empty.setVisibility(filtered.isEmpty()?View.VISIBLE:View.GONE);
        emptyTitle.setText(clips.isEmpty()?"Здесь будут мемы":"Ничего не найдено");
        emptyTip.setText(clips.isEmpty()?"Импортируйте видео с телефона или загрузите каталог из облака.":"Попробуйте другой запрос, папку или добавьте видео.");
    }
    String formatBytes(long bytes){if(bytes<1024)return bytes+" Б";if(bytes<1024*1024)return String.format(Locale.US,"%.0f КБ",bytes/1024.0);return String.format(Locale.US,"%.1f МБ",bytes/(1024.0*1024));}
    void toast(String text){Toast.makeText(this,text,Toast.LENGTH_LONG).show();}
    boolean ready(){if(busy){toast("Дождитесь завершения операции");return false;}return true;}
    String suggestedFolder(){return folders.contains(current)?current:NONE;}
    void newFolder(){if(!ready())return;EditText e=new EditText(this);e.setSingleLine();e.setHint("Например, Смех");
        new AlertDialog.Builder(this).setTitle("Новая папка").setView(e).setPositiveButton("Создать",(d,w)->{
            String name=e.getText().toString().trim();if(name.isEmpty()||name.length()>50||Arrays.asList(ALL,OFFLINE,FAVORITES).contains(name)){toast("Введите другое название");return;}
            if(!folders.add(name)){toast("Такая папка уже есть");return;}current=name;save();refresh();
        }).setNegativeButton("Отмена",null).show();}
    void addMenu(){if(!ready())return;
        String[] options={"Видео с телефона (можно несколько)","Видео по прямой HTTPS-ссылке","JSON-каталог по ссылке","JSON-каталог из файла","Найти видеомемы в браузере"};
        new AlertDialog.Builder(this).setTitle("Добавить видео").setItems(options,(dialog,i)->{
            if(i==0){importFolder=suggestedFolder();pick("video/mp4",PICK_VIDEO,true);}
            else if(i==1)addUrl();
            else if(i==2)catalogUrl();
            else if(i==3)pick("application/json",PICK_CATALOG,false);
            else {try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://mem.video/poisk?q=%D0%BC%D0%B5%D0%BB%D0%BB%D1%81%D1%82%D1%80%D0%BE%D0%B9")));}catch(Exception e){toast("Не удалось открыть браузер");}}
        }).show();}
    void settingsMenu(){if(!ready())return;
        ArrayList<String> actions=new ArrayList<>(Arrays.asList("Управление папками","Справка"));
        new AlertDialog.Builder(this).setTitle("Настройки").setItems(actions.toArray(new String[0]),(d,n)->{
            if(n==0)manageFolders();else new AlertDialog.Builder(this).setTitle("Как работает каталог").setMessage("Добавьте свои MP4 с аудио или каталог прямых ссылок на разрешённые к скачиванию видео. Ролики скачиваются только на телефон и доступны без интернета. Удаление приложения удаляет внутреннюю коллекцию.").setPositiveButton("Понятно",null).show();
        }).show();
    }
    void manageFolders(){ArrayList<String> f=new ArrayList<>(folders);f.remove(NONE);if(f.isEmpty()){toast("Сначала создайте папку");return;}
        new AlertDialog.Builder(this).setTitle("Удалить папку").setItems(f.toArray(new String[0]),(d,i)->new AlertDialog.Builder(this).setMessage("Удалить папку «"+f.get(i)+"»? Видео останутся в разделе «Без папки».").setPositiveButton("Удалить",(dd,ww)->{
            String old=f.get(i);for(Clip c:clips)if(c.folder.equals(old))c.folder=NONE;folders.remove(old);if(current.equals(old))current=ALL;save();refresh();
        }).setNegativeButton("Отмена",null).show()).show();
    }
    void pick(String mime,int request,boolean multi){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType(mime);i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multi);
        try{startActivityForResult(i,request);}catch(Exception e){toast("Не удалось открыть файлы");}}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(result!=RESULT_OK||data==null||!ready())return;
        if(request==PICK_CATALOG&&data.getData()!=null){Uri u=data.getData();runTask("Импорт каталога",()->{try(InputStream in=getContentResolver().openInputStream(u)){return parseCatalog(read(in,MAX_CATALOG));}},this::mergeCatalog);return;}
        if(request==PICK_VIDEO){ArrayList<Uri> uris=new ArrayList<>();if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());else if(data.getData()!=null)uris.add(data.getData());
            if(uris.isEmpty())return;String dest=importFolder;
            runTask("Импорт видео",()->{ArrayList<Clip> added=new ArrayList<>();int fails=0;for(Uri u:uris){if(cancelled)break;Clip c=Clip.create(displayName(u),dest,"");try(InputStream in=getContentResolver().openInputStream(u)){store(in,c);added.add(c);}catch(Exception ex){fails++;}showProgress(added.size()+fails,uris.size());}return new ImportResult(added,fails);},r->{clips.addAll(r.clips);save();refresh();toast("Добавлено: "+r.clips.size()+"; пропущено: "+r.fails);});
        }
    }
    String displayName(Uri u){try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst()){String n=c.getString(0);if(n!=null)return clean(n.replaceFirst("(?i)\\.mp4$",""),150,"Видео");}}catch(Exception ignored){}return "Видео";}
    EditText field(String hint){EditText e=new EditText(this);e.setSingleLine(true);e.setTextSize(15);e.setHint(hint);return e;}
    LinearLayout form(){LinearLayout l=column();l.setPadding(dp(20),dp(8),dp(20),0);return l;}
    void addUrl(){LinearLayout f=form();EditText t=field("Название реплики"),u=field("https://…/video.mp4");u.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);f.addView(t);f.addView(u);
        new AlertDialog.Builder(this).setTitle("Прямая ссылка на MP4").setView(f).setMessage("Используйте только видео, которое вам разрешено скачивать.").setPositiveButton("Добавить",(d,w)->{
            String url=u.getText().toString().trim();if(!https(url)){toast("Нужна прямая HTTPS-ссылка");return;}for(Clip c:clips)if(c.url.equals(url)){toast("Видео уже в каталоге");return;}
            Clip c=Clip.create(clean(t.getText().toString(),150,"Видео"),suggestedFolder(),url);clips.add(c);save();refresh();openClip(c);
        }).setNegativeButton("Отмена",null).show();}
    void catalogUrl(){EditText url=field("https://…/catalog.json");url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);LinearLayout l=form();l.addView(url);
        new AlertDialog.Builder(this).setTitle("Каталог из облака").setView(l).setMessage("JSON со списком названий, папок и прямых HTTPS-ссылок на MP4.").setPositiveButton("Импорт",(d,w)->{
            String u=url.getText().toString().trim();if(!https(u)){toast("Нужна HTTPS-ссылка");return;}
            runTask("Загрузка каталога",()->{HttpURLConnection conn=connect(u);try(InputStream in=conn.getInputStream()){return parseCatalog(read(in,MAX_CATALOG));}finally{conn.disconnect();}},this::mergeCatalog);
        }).setNegativeButton("Отмена",null).show();}
    static String clean(String s,int max,String fallback){if(s==null)return fallback;s=s.trim();if(s.isEmpty())return fallback;return s.substring(0,Math.min(max,s.length()));}
    static boolean https(String u){try{URI p=new URI(u);return "https".equalsIgnoreCase(p.getScheme())&&p.getHost()!=null&&p.getUserInfo()==null;}catch(Exception e){return false;}}
    static String read(InputStream in,long max)throws Exception{if(in==null)throw new IOException("Файл недоступен");ByteArrayOutputStream out=new ByteArrayOutputStream();copy(in,out,max,null);return out.toString(StandardCharsets.UTF_8.name());}
    static void copy(InputStream in,OutputStream out,long max,MainActivity owner)throws IOException{
        byte[] b=new byte[32768];long count=0;int n;while((n=in.read(b))!=-1){if(owner!=null&&owner.cancelled)throw new InterruptedIOException("Отменено");count+=n;if(count>max)throw new IOException("Файл слишком большой");out.write(b,0,n);}if(count==0)throw new IOException("Пустой файл");
    }
    HttpURLConnection connect(String u)throws Exception{
        for(int i=0;i<5;i++){if(!https(u))throw new IOException("Разрешён только HTTPS");HttpURLConnection c=(HttpURLConnection)new URL(u).openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(20000);
            int code=c.getResponseCode();if(code>=300&&code<400){String next=c.getHeaderField("Location");c.disconnect();if(next==null)throw new IOException("Пустое перенаправление");u=new URL(new URL(u),next).toString();continue;}if(code<200||code>=300){c.disconnect();throw new IOException("HTTP "+code);}return c;
        }throw new IOException("Слишком много перенаправлений");
    }
    ArrayList<Clip> parseCatalog(String json)throws Exception{
        Object obj=new JSONTokener(json).nextValue();JSONArray a=obj instanceof JSONArray?(JSONArray)obj:((JSONObject)obj).getJSONArray("clips");
        if(a.length()>3000)throw new IOException("Максимум 3000 записей за импорт");ArrayList<Clip> result=new ArrayList<>();
        for(int i=0;i<a.length();i++){JSONObject j=a.getJSONObject(i);String u=j.getString("url").trim();if(!https(u))throw new IOException("Некорректная ссылка в записи "+(i+1));String f=clean(j.optString("folder"),50,NONE);if(Arrays.asList(ALL,FAVORITES,OFFLINE).contains(f))f=NONE;result.add(Clip.create(clean(j.getString("title"),150,"Видео"),f,u));}
        return result;
    }
    void mergeCatalog(ArrayList<Clip> result){HashSet<String> used=new HashSet<>();for(Clip c:clips)used.add(c.url);int n=0;for(Clip c:result)if(used.add(c.url)){clips.add(c);folders.add(c.folder);n++;}save();refresh();toast("Добавлено: "+n+"; повторов: "+(result.size()-n));}
    void store(InputStream in,Clip c)throws Exception{
        File part=new File(directory,c.id+".part"),target=file(c);try{
            if(in==null)throw new IOException("Файл недоступен");try(FileOutputStream out=new FileOutputStream(part)){copy(in,out,MAX_VIDEO,this);out.getFD().sync();}
            validate(part);if(!part.renameTo(target))throw new IOException("Ошибка сохранения");
        }finally{part.delete();}
    }
    static void validate(File f)throws Exception{
        try(RandomAccessFile r=new RandomAccessFile(f,"r")){if(r.length()<12)throw new IOException("Некорректный MP4");r.seek(4);byte[] type=new byte[4];r.readFully(type);if(!"ftyp".equals(new String(type,StandardCharsets.US_ASCII)))throw new IOException("Нужен файл MP4");}
        MediaExtractor m=new MediaExtractor();boolean video=false,audio=false;
        try{m.setDataSource(f.getAbsolutePath());for(int i=0;i<m.getTrackCount();i++){String mime=m.getTrackFormat(i).getString(MediaFormat.KEY_MIME);if(mime!=null){video|=mime.startsWith("video/");audio|=mime.startsWith("audio/");}}}finally{m.release();}
        if(!video||!audio)throw new IOException("Видео должно содержать видео- и аудиодорожку");
    }
    void fetch(Clip c)throws Exception{HttpURLConnection conn=connect(c.url);try(InputStream in=conn.getInputStream()){store(in,c);}finally{conn.disconnect();}}
    void downloadOne(Clip c){if(!ready()||downloaded(c))return;
        new AlertDialog.Builder(this).setTitle("Скачать на телефон?").setMessage("Подтвердите, что у вас есть право скачивать это видео.").setPositiveButton("Скачать",(d,w)->runTask("Загрузка видео",()->{fetch(c);return c;},v->{refresh();play(c);})).setNegativeButton("Отмена",null).show();}
    void downloadAll(){if(!ready())return;ArrayList<Clip> pending=new ArrayList<>();for(Clip c:clips)if(!downloaded(c)&&https(c.url))pending.add(c);if(pending.isEmpty()){toast("Нет новых видео для загрузки");return;}
        new AlertDialog.Builder(this).setTitle("Скачать "+pending.size()+" видео?").setMessage("Видео будут храниться только на телефоне. Подтвердите право скачивать все выбранные ролики. Рекомендуется Wi-Fi.").setPositiveButton("Скачать",(d,w)->runTask("Скачивание коллекции",()->{
            int ok=0,bad=0;for(Clip c:pending){if(cancelled)break;try{fetch(c);ok++;}catch(Exception e){bad++;}showProgress(ok+bad,pending.size());}return new int[]{ok,bad};},r->{refresh();toast("Загружено: "+r[0]+"; не удалось: "+r[1]+(cancelled?" (отменено)":""));})).setNegativeButton("Отмена",null).show();}
    void openClip(Clip c){if(!ready())return;if(downloaded(c)){play(c);return;}if(https(c.url)){new AlertDialog.Builder(this).setTitle(c.title).setMessage("Видео ещё не скачано. После загрузки его можно смотреть офлайн.").setPositiveButton("Скачать",(d,w)->downloadOne(c)).setNeutralButton("Управление",(d,w)->manage(c)).setNegativeButton("Отмена",null).show();}else manage(c);}
    void play(Clip c){if(!downloaded(c)){toast("Видео не найдено");return;}
        Dialog dlg=new Dialog(this);LinearLayout root=column();root.setBackgroundColor(BG);root.setPadding(dp(12),dp(10),dp(12),dp(14));
        LinearLayout top=row();TextView title=bold(c.title,18,WHITE);top.addView(title,new LinearLayout.LayoutParams(0,-2,1));top.addView(button("✕",false,dlg::dismiss));root.addView(top);gap(root,12);
        VideoView video=new VideoView(this);FrameLayout frame=new FrameLayout(this);frame.setBackgroundColor(0xff000000);frame.addView(video,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));root.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        MediaController controls=new MediaController(this);controls.setAnchorView(video);video.setMediaController(controls);video.setVideoURI(Uri.fromFile(file(c)));
        video.setOnPreparedListener(mp->{video.start();});video.setOnErrorListener((mp,what,extra)->{toast("Не удалось воспроизвести файл");return true;});
        gap(root,12);LinearLayout b=row();addWeighted(b,button("Поделиться",true,()->share(c)));addWeighted(b,button(c.favorite?"★ Избранное":"☆ Избранное",false,()->{c.favorite=!c.favorite;save();refresh();dlg.dismiss();}));b.addView(button("⋯",false,()->{dlg.dismiss();manage(c);}));root.addView(b);
        dlg.setContentView(root);dlg.setOnDismissListener(x->video.stopPlayback());dlg.show();if(dlg.getWindow()!=null){dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);dlg.getWindow().setLayout(-1,Math.min(getResources().getDisplayMetrics().heightPixels-dp(60),dp(570)));}
    }
    void share(Clip c){Uri uri=Uri.parse("content://com.mellmemes.catalog.clips/"+c.id+".mp4");Intent i=new Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri("Видео",uri));try{startActivity(Intent.createChooser(i,"Поделиться мемом"));}catch(Exception ex){toast("Поделиться не удалось");}}
    void manage(Clip c){if(!ready())return;ArrayList<String> opts=new ArrayList<>(Arrays.asList("Переместить в папку","Переименовать",c.favorite?"Убрать из избранного":"В избранное"));if(downloaded(c)&&https(c.url))opts.add("Удалить офлайн-копию");opts.add("Удалить из каталога");
        new AlertDialog.Builder(this).setTitle(c.title).setItems(opts.toArray(new String[0]),(d,n)->{String a=opts.get(n);
            if(n==0){String[] f=folders.toArray(new String[0]);new AlertDialog.Builder(this).setTitle("Выберите папку").setItems(f,(dd,i)->{c.folder=f[i];save();refresh();}).setNegativeButton("Отмена",null).show();}
            else if(n==1){EditText e=field("Название");e.setText(c.title);new AlertDialog.Builder(this).setTitle("Переименовать").setView(e).setPositiveButton("Сохранить",(dd,w)->{c.title=clean(e.getText().toString(),150,c.title);save();refresh();}).setNegativeButton("Отмена",null).show();}
            else if(n==2){c.favorite=!c.favorite;save();refresh();}
            else {boolean only=a.equals("Удалить офлайн-копию");new AlertDialog.Builder(this).setTitle(a+"?").setMessage(only?"Ссылку можно будет скачать повторно.":"Внутренняя копия видео будет удалена.").setPositiveButton("Удалить",(dd,w)->{File p=file(c);if(p.exists()&&!p.delete()){toast("Ошибка удаления");return;}images.remove(c.id);thumbnailFailed.remove(c.id);if(!only)clips.remove(c);save();refresh();}).setNegativeButton("Отмена",null).show();}
        }).show();
    }
    static class ImportResult{final ArrayList<Clip> clips;final int fails;ImportResult(ArrayList<Clip> c,int f){clips=c;fails=f;}}
    interface Task<T>{T run()throws Exception;}
    interface Completed<T>{void accept(T result);}
    ProgressDialog progress;
    <T> void runTask(String title,Task<T> work,Completed<T> done){
        if(!ready())return;busy=true;cancelled=false;
        ProgressDialog p=new ProgressDialog(this);progress=p;p.setMessage(title);p.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);p.setIndeterminate(true);p.setCancelable(false);p.setButton(DialogInterface.BUTTON_NEGATIVE,"Отменить",(DialogInterface.OnClickListener)(d,w)->cancelled=true);p.show();
        worker.execute(()->{try{T v=work.run();runOnUiThread(()->{if(destroyed)return;p.dismiss();progress=null;busy=false;done.accept(v);});}catch(Exception e){runOnUiThread(()->{if(destroyed)return;p.dismiss();progress=null;busy=false;refresh();toast(cancelled?"Операция отменена":"Ошибка: "+clean(e.getMessage(),200,"не удалось выполнить операцию"));});}});
    }
    void showProgress(int now,int total){runOnUiThread(()->{if(progress!=null){progress.setIndeterminate(false);progress.setMax(total);progress.setProgress(now);}});}
    class ClipAdapter extends BaseAdapter{
        public int getCount(){return filtered.size();}public Object getItem(int i){return filtered.get(i);}public long getItemId(int i){return i;}
        public View getView(int i,View unused,android.view.ViewGroup parent){
            Clip c=filtered.get(i);LinearLayout line=row();line.setPadding(dp(8),dp(8),dp(4),dp(8));line.setBackground(bg(PANEL,12));
            FrameLayout thumb=new FrameLayout(MainActivity.this);thumb.setBackground(bg(0xff323747,9));thumb.setClipToOutline(true);
            TextView mark=bold("▶",24,ACCENT);mark.setGravity(Gravity.CENTER);thumb.addView(mark,new FrameLayout.LayoutParams(-1,-1));
            ImageView image=new ImageView(MainActivity.this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);thumb.addView(image,new FrameLayout.LayoutParams(-1,-1));line.addView(thumb,new LinearLayout.LayoutParams(dp(96),dp(65)));
            LinearLayout body=column();body.setPadding(dp(12),0,dp(4),0);TextView title=bold(c.title,16,WHITE);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);body.addView(title);gap(body,4);
            body.addView(label(c.folder+" · "+(downloaded(c)?formatBytes(file(c).length())+" · Офлайн":"Не скачано"),12,downloaded(c)?ACCENT:MUTED));line.addView(body,new LinearLayout.LayoutParams(0,-2,1));
            TextView menu=bold(c.favorite?"★  ⋯":"⋯",19,c.favorite?ACCENT:MUTED);menu.setGravity(Gravity.CENTER);menu.setMinWidth(dp(46));menu.setMinHeight(dp(48));menu.setContentDescription("Управление "+c.title);menu.setOnClickListener(v->manage(c));line.addView(menu);
            if(downloaded(c)){Bitmap b=images.get(c.id);if(b!=null)image.setImageBitmap(b);else if(!thumbnailFailed.contains(c.id)&&thumbnailPending.add(c.id)){thumbs.execute(()->{
                MediaMetadataRetriever m=new MediaMetadataRetriever();Bitmap bitmap=null;try{m.setDataSource(file(c).getAbsolutePath());bitmap=m.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,192,128);}catch(Exception ignored){}finally{try{m.release();}catch(Exception ignored){}}
                if(bitmap!=null){images.put(c.id,bitmap);thumbnailPending.remove(c.id);runOnUiThread(()->{if(!destroyed)adapter.notifyDataSetChanged();});}else{thumbnailFailed.add(c.id);thumbnailPending.remove(c.id);}
            });}}
            // Explicit click on each row guarantees playback even with child actions.
            line.setOnClickListener(v->openClip(c));line.setOnLongClickListener(v->{manage(c);return true;});LinearLayout wrap=column();wrap.setPadding(0,0,0,dp(8));wrap.addView(line,new LinearLayout.LayoutParams(-1,-2));return wrap;
        }
    }
    @Override protected void onDestroy(){destroyed=true;cancelled=true;worker.shutdownNow();thumbs.shutdownNow();super.onDestroy();}
}
