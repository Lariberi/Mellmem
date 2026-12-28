package com.mellmemes.catalog;

import org.json.JSONObject;
import org.json.JSONException;
import java.util.UUID;

final class Clip {
    final String id;
    String title, folder, url;
    boolean favorite;
    Clip(String id, String title, String folder, String url, boolean favorite) {
        this.id = id; this.title = title; this.folder = folder; this.url = url; this.favorite = favorite;
    }
    static Clip create(String title, String folder, String url) {
        return new Clip(UUID.randomUUID().toString(), title, folder, url, false);
    }
    static Clip fromStorage(JSONObject j) throws JSONException {
        String id = j.getString("id");
        UUID.fromString(id);
        return new Clip(id, j.getString("title"), j.optString("folder", "Без папки"),
            j.optString("url", ""), j.optBoolean("favorite"));
    }
    JSONObject toJson() throws JSONException {
        return new JSONObject().put("id",id).put("title",title).put("folder",folder).put("url",url).put("favorite",favorite);
    }
}
