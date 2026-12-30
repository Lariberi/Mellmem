package com.mellmemes.catalog;

import android.app.Dialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.*;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import java.io.*;
import java.util.*;

@OptIn(markerClass = UnstableApi.class)
final class VideoEditor {
    final MainActivity a;
    final Clip source;
    final Handler handler=new Handler(Looper.getMainLooper());
    Dialog dialog;
    VideoView preview;
    SeekBar position, startBar, endBar;
    TextView positionLabel, rangeLabel, playButton, trimButton, splitButton;
    int duration, start, end;
    boolean prepared, closed, exporting, scrubbing, previewRange;
    Transformer transformer;
    ProgressDialog progress;
    final ArrayList<File> outputs=new ArrayList<>();
    final ArrayList<Clip> edits=new ArrayList<>();
    final ArrayList<int[]> ranges=new ArrayList<>();
    int part;
    static final int MIN_MS=100;
    VideoEditor(MainActivity a, Clip source){this.a=a;this.source=source;}
    String time(int ms){ return String.format(Locale.ROOT,"%d:%02d.%03d",ms/60000,(ms/1000)%60,ms%1000); }
    void open(){
        dialog=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
        LinearLayout outer=a.column();outer.setBackgroundColor(MainActivity.BG);
        outer.setPadding(a.dp(16),a.dp(12),a.dp(16),a.dp(12));
        LinearLayout heading=a.row();TextView title=a.bold("Редактор видео",22,MainActivity.WHITE);
        heading.addView(title,new LinearLayout.LayoutParams(0,-2,1));heading.addView(a.button("Закрыть",false,()->dialog.dismiss()));outer.addView(heading);
        ScrollView scroll=new ScrollView(a);LinearLayout body=a.column();body.setPadding(0,a.dp(8),0,a.dp(16));
        scroll.addView(body);outer.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        FrameLayout frame=new FrameLayout(a);frame.setBackgroundColor(Color.BLACK);
        preview=new VideoView(a);frame.addView(preview,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));body.addView(frame,new LinearLayout.LayoutParams(-1,a.dp(210)));
        positionLabel=a.bold("Загрузка видео…",14,MainActivity.WHITE);body.addView(positionLabel);a.gap(body,4);
        position=slider("Позиция разреза");body.addView(position);
        LinearLayout play=a.row();playButton=a.button("▶ Воспроизвести",false,this::toggle);a.addWeighted(play,playButton);play.addView(a.button("К началу",false,()->seek(0)));body.addView(play);
        a.gap(body,12);rangeLabel=a.bold("Фрагмент",16,MainActivity.WHITE);body.addView(rangeLabel);
        body.addView(a.label("Начало фрагмента",13,MainActivity.MUTED));startBar=slider("Начало фрагмента");body.addView(startBar);
        body.addView(a.label("Конец фрагмента",13,MainActivity.MUTED));endBar=slider("Конец фрагмента");body.addView(endBar);
        LinearLayout bounds=a.row();a.addWeighted(bounds,a.button("Начало = позиция",false,()->setStart(position.getProgress())));bounds.addView(a.button("Конец = позиция",false,()->setEnd(position.getProgress())),new LinearLayout.LayoutParams(0,-2,1));body.addView(bounds);a.gap(body,8);body.addView(a.button("▶ Просмотр фрагмента",false,this::playRange));a.gap(body,8);
        trimButton=a.button("Сохранить фрагмент",true,()->export(false));body.addView(trimButton);a.gap(body,8);
        splitButton=a.button("Разделить в позиции",false,()->export(true));body.addView(splitButton);a.gap(body,8);
        body.addView(a.label("Фрагмент или обе части сохраняются в той же папке. Оригинал не изменяется.",12,MainActivity.MUTED));
        listen(position,0);listen(startBar,1);listen(endBar,2);update();
        preview.setOnPreparedListener(mp->{
            if(closed)return;
            duration=preview.getDuration();if(duration<MIN_MS){a.toast("Видео слишком короткое");dialog.dismiss();return;}
            prepared=true;start=0;end=duration;
            position.setMax(duration);startBar.setMax(duration);endBar.setMax(duration);
            position.setProgress(0);startBar.setProgress(0);endBar.setProgress(duration);
            position.setEnabled(true);startBar.setEnabled(true);endBar.setEnabled(true);
            preview.seekTo(0);update();handler.post(tick);
        });
        preview.setOnCompletionListener(mp->{position.setProgress(duration);playButton.setText("▶ Воспроизвести");update();});
        preview.setOnErrorListener((mp,what,extra)->{a.toast("Не удалось открыть видео в редакторе");dialog.dismiss();return true;});
        dialog.setOnDismissListener(d->{closed=true;handler.removeCallbacks(tick);preview.stopPlayback();if(!exporting)a.editor=null;});
        dialog.setContentView(outer);dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT);
        preview.setVideoURI(a.videoUri(source));
    }
    SeekBar slider(String name){
        SeekBar s=new SeekBar(a);s.setContentDescription(name);s.setEnabled(false);s.setMax(1);
        s.setProgressTintList(android.content.res.ColorStateList.valueOf(MainActivity.ACCENT));
        s.setThumbTintList(android.content.res.ColorStateList.valueOf(MainActivity.ACCENT));return s;
    }
    void listen(SeekBar s,int type){
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onStartTrackingTouch(SeekBar bar){scrubbing=true;previewRange=false;pause();}
            @Override public void onStopTrackingTouch(SeekBar bar){scrubbing=false;}
            @Override public void onProgressChanged(SeekBar bar,int v,boolean user){
                if(!prepared||!user)return;
                if(type==0)seek(v);else if(type==1)setStart(v);else setEnd(v);
            }
        });
    }
    void pause(){if(prepared&&preview.isPlaying())preview.pause();if(playButton!=null)playButton.setText("▶ Воспроизвести");}
    void seek(int ms){if(!prepared)return;int v=Math.max(0,Math.min(duration,ms));preview.seekTo(v);position.setProgress(v);update();}
    void setStart(int v){if(!prepared)return;pause();start=Math.min(Math.max(0,v),end-MIN_MS);startBar.setProgress(start);seek(start);update();}
    void setEnd(int v){if(!prepared)return;pause();end=Math.max(start+MIN_MS,Math.min(duration,v));endBar.setProgress(end);seek(end);update();}
    void playRange(){if(!prepared)return;pause();seek(start);previewRange=true;preview.start();playButton.setText("⏸ Пауза");}
    void toggle(){if(!prepared)return;previewRange=false;if(preview.isPlaying())pause();else{if(position.getProgress()>=duration)seek(0);preview.start();playButton.setText("⏸ Пауза");}}
    final Runnable tick=new Runnable(){@Override public void run(){
        if(closed||!prepared)return;
        if(!scrubbing&&preview.isPlaying()){int current=preview.getCurrentPosition();if(previewRange&&current>=end){pause();seek(end);previewRange=false;}else{position.setProgress(Math.min(duration,current));update();}}
        handler.postDelayed(this,150);
    }};
    void update(){
        if(positionLabel==null||rangeLabel==null||trimButton==null||splitButton==null)return;
        int cursor=position==null?0:position.getProgress();
        positionLabel.setText(prepared?time(cursor)+" / "+time(duration):"Загрузка видео…");
        rangeLabel.setText("Фрагмент: "+time(start)+" — "+time(end)+"  ("+time(end-start)+")");
        boolean valid=prepared&&end-start>=MIN_MS&&(start>0||end<duration),split=prepared&&cursor>=MIN_MS&&cursor<=duration-MIN_MS;
        trimButton.setEnabled(valid);trimButton.setAlpha(valid?1f:.45f);splitButton.setEnabled(split);splitButton.setAlpha(split?1f:.45f);
        playButton.setEnabled(prepared);
    }
    void export(boolean split){
        if(!prepared||exporting||!a.ready()||!a.storageReady())return;
        int cursor=position.getProgress();
        if(split&&(cursor<MIN_MS||duration-cursor<MIN_MS)){a.toast("Выберите точку внутри видео");return;}
        if(!split&&(end-start<MIN_MS||(start==0&&end==duration))){a.toast("Выберите начало или конец фрагмента");return;}
        if(split){
            ranges.add(new int[]{0,cursor});ranges.add(new int[]{cursor,duration});
            edits.add(Clip.create(MainActivity.clean(source.title,130,"Видео")+" — часть 1",source.folder,""));
            edits.add(Clip.create(MainActivity.clean(source.title,130,"Видео")+" — часть 2",source.folder,""));
        }else{
            ranges.add(new int[]{start,end});edits.add(Clip.create(MainActivity.clean(source.title,130,"Видео")+" — фрагмент",source.folder,""));
        }
        exporting=true;a.busy=true;a.cancelled=false;dialog.dismiss();
        progress=new ProgressDialog(a);progress.setTitle("Редактирование");progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);progress.setMax(ranges.size()*100);progress.setCancelable(false);
        progress.setButton(DialogInterface.BUTTON_NEGATIVE,"Отменить",(d,w)->cancel());progress.show();
        next();
    }
    void next(){
        if(!exporting)return;
        if(part>=ranges.size()){persist();return;}
        int[] range=ranges.get(part);
        progress.setMessage("Обработка "+(part+1)+" из "+ranges.size());progress.setProgress(part*100);
        try{
            File out=new File(a.getCacheDir(),"mell-edit-"+UUID.randomUUID()+".mp4");outputs.add(out);
            MediaItem.ClippingConfiguration.Builder cb=new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(range[0]);
            if(range[1]<duration)cb.setEndPositionMs(range[1]);
            MediaItem item=new MediaItem.Builder().setUri(a.videoUri(source)).setClippingConfiguration(cb.build()).build();
            EditedMediaItem edited=new EditedMediaItem.Builder(item).build();
            transformer=new Transformer.Builder(a).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(new Transformer.Listener(){
                    @Override public void onCompleted(Composition composition,ExportResult result){
                        if(!exporting)return;handler.removeCallbacks(report);transformer=null;part++;next();
                    }
                    @Override public void onError(Composition composition,ExportResult result,ExportException error){fail(error.getMessage());}
                }).build();
            transformer.start(edited,out.getAbsolutePath());handler.post(report);
        }catch(Exception e){fail(e.getMessage());}
    }
    final Runnable report=new Runnable(){@Override public void run(){
        if(!exporting||transformer==null)return;
        ProgressHolder p=new ProgressHolder();int state=transformer.getProgress(p);
        if(state==Transformer.PROGRESS_STATE_AVAILABLE)progress.setProgress(part*100+p.progress);
        handler.postDelayed(this,200);
    }};
    void persist(){
        handler.removeCallbacks(report);if(progress!=null){progress.dismiss();progress=null;}transformer=null;
        a.busy=false;exporting=false;a.editor=null;
        a.runTask("Сохранение результата",()->{
            ArrayList<Clip> written=new ArrayList<>();
            try{
                for(int i=0;i<edits.size();i++){
                    if(a.cancelled)throw new InterruptedIOException("Отменено");
                    Clip c=edits.get(i);try(InputStream in=new FileInputStream(outputs.get(i))){a.store(in,c);}
                    written.add(c);a.showProgress(i+1,edits.size());
                }
                return written;
            }catch(Exception e){
                for(Clip c:written){try{a.vault.remove(a.videoName(c));}catch(Exception ignored){}a.knownHashes.remove(c.sha256,c.id);}
                throw e;
            }finally{cleanup();}
        },written->{a.clips.addAll(written);a.save();a.refresh();a.toast("Сохранено видео: "+written.size()+"; оригинал сохранён");});
    }
    void cleanup(){for(File f:outputs)f.delete();outputs.clear();}
    void fail(String message){
        if(!exporting)return;
        exporting=false;handler.removeCallbacks(report);if(transformer!=null){try{transformer.cancel();}catch(Exception ignored){}transformer=null;}
        if(progress!=null){progress.dismiss();progress=null;}cleanup();a.busy=false;a.editor=null;
        if(!a.destroyed)a.toast("Редактирование не завершено: "+MainActivity.clean(message,150,"ошибка экспорта"));
    }
    void cancel(){fail("отменено");}
    void destroy(){if(exporting)cancel();else if(dialog!=null&&dialog.isShowing())dialog.dismiss();handler.removeCallbacksAndMessages(null);}
}
