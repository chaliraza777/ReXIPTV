/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv;

import androidx.recyclerview.widget.RecyclerView;

/** The same scrolling in every list: a hard swipe glides at a normal speed, so pictures keep up and nothing stutters. */
public final class Smooth {
    private Smooth(){}
    public static void on(RecyclerView rv){
        final int max=(int)(3800*rv.getResources().getDisplayMetrics().density);
        rv.setItemViewCacheSize(10);
        rv.getRecycledViewPool().setMaxRecycledViews(0,24);
        rv.setOnFlingListener(new RecyclerView.OnFlingListener(){
            @Override public boolean onFling(int vx,int vy){
                if(Math.abs(vy)<=max) return false; // an ordinary swipe: as always
                return rv.fling(vx,vy>0?max:-max);
            }
        });
    }
}
