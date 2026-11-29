package it.ampy.ampycam;

import java.io.*;
import java.util.*;
import java.nio.file.Files;

/** Bounded compressed RAM; lossless byte-for-byte spill into private temporary cache. */
final class FrameStore extends AbstractList<byte[]> {
    private static final long DISK_LIMIT=192L*1024*1024;
    private static final long RESERVE=128L*1024*1024;
    private final File cache;
    private final long limit;
    private final ArrayList<Object> entries=new ArrayList<>();
    private long ram,disk;
    long bytes,writeMs;
    int diskCount;
    FrameStore(File cache,long limit){this.cache=cache;this.limit=limit;}
    @Override public int size(){return entries.size();}
    void store(byte[] data)throws IOException{
        if(ram+data.length<=limit){entries.add(data);ram+=data.length;bytes+=data.length;return;}
        if(disk+data.length>DISK_LIMIT||cache.getUsableSpace()<RESERVE+data.length)throw new IOException("Cache limit");
        long start=android.os.SystemClock.elapsedRealtime();
        File file=File.createTempFile("ampy_fusion_",".jpg",cache);
        boolean ok=false;
        try(FileOutputStream out=new FileOutputStream(file)){out.write(data);ok=true;}
        finally{if(!ok)file.delete();}
        entries.add(file);disk+=data.length;bytes+=data.length;diskCount++;writeMs+=android.os.SystemClock.elapsedRealtime()-start;
    }
    @Override public byte[] get(int index){
        Object entry=entries.get(index);
        if(entry instanceof byte[])return (byte[])entry;
        try{return Files.readAllBytes(((File)entry).toPath());}catch(IOException ex){throw new java.io.UncheckedIOException(ex);}
    }
    @Override public void clear(){for(Object e:entries)if(e instanceof File)((File)e).delete();entries.clear();ram=0;disk=0;}
}
