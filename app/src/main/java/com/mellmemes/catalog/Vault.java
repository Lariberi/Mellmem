package com.mellmemes.catalog;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

final class Vault {
    final ContentResolver resolver;
    final Uri tree, root;
    final Map<String, Entry> entries = new HashMap<>();
    static final class Entry {
        final Uri uri; final long size;
        Entry(Uri uri, long size) { this.uri=uri; this.size=size; }
    }
    Vault(Context context, Uri tree) throws Exception {
        this.resolver=context.getContentResolver(); this.tree=tree;
        root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        reload();
    }
    synchronized void reload() throws Exception {
        Map<String, Entry> found=new HashMap<>();
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        try(Cursor c=resolver.query(children,new String[]{Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE},null,null,null)) {
            if(c==null) throw new IOException("Папка недоступна");
            while(c.moveToNext()) found.put(c.getString(1),new Entry(DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0)),c.getLong(2)));
        }
        entries.clear(); entries.putAll(found);
    }
    synchronized Entry get(String name) { return entries.get(name); }
    synchronized boolean remove(String name) throws Exception {
        Entry e=entries.get(name); if(e==null)return true;
        if(!DocumentsContract.deleteDocument(resolver,e.uri))return false;
        entries.remove(name);return true;
    }
    synchronized void write(String name,String mime,InputStream input,long limit) throws Exception {
        Entry e=entries.get(name); boolean created=e==null;
        Uri uri=created?DocumentsContract.createDocument(resolver,root,mime,name):e.uri;
        if(uri==null)throw new IOException("Не удалось создать файл");
        try {
            try(OutputStream out=resolver.openOutputStream(uri,"wt")) {
                if(out==null)throw new IOException("Папка недоступна для записи");
                MainActivity.copy(input,out,limit,null);
            }
            reload();
            if(get(name)==null)throw new IOException("Файл не найден после записи");
        } catch(Exception ex) {
            if(created)try{DocumentsContract.deleteDocument(resolver,uri);}catch(Exception ignored){}
            try{reload();}catch(Exception ignored){}
            throw ex;
        }
    }
    synchronized JSONObject bestIndex() {
        JSONObject best=null;
        for(String name:new String[]{"catalog-a.json","catalog-b.json"}) {
            Entry e=get(name); if(e==null)continue;
            try(InputStream in=resolver.openInputStream(e.uri)) {
                JSONObject j=new JSONObject(MainActivity.read(in,MainActivity.MAX_CATALOG));
                j.getJSONArray("clips"); j.getLong("revision");
                if(best==null||j.getLong("revision")>best.getLong("revision"))best=j;
            }catch(Exception ignored){}
        }
        return best;
    }
    synchronized void saveIndex(JSONObject json) throws Exception {
        String name=(json.getLong("revision")%2==0)?"catalog-a.json":"catalog-b.json";
        byte[] bytes=json.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try(InputStream in=new ByteArrayInputStream(bytes)){write(name,"application/json",in,MainActivity.MAX_CATALOG);}
        Entry e=get(name);
        try(InputStream in=resolver.openInputStream(e.uri)) {
            JSONObject check=new JSONObject(MainActivity.read(in,MainActivity.MAX_CATALOG));
            if(!check.toString().equals(json.toString()))throw new IOException("Не удалось проверить сохранение каталога");
        }
    }
}
