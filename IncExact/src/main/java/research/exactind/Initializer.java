package research.exactind;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Section 7.5 and Algorithms 7-9. Bounded sorted runs build each per-attribute L_A. */
final class Initializer {
    static final class Item {
        String value; TreeMap<Integer,Long> frequencies = new TreeMap<>();
        Item(String value) {this.value=value;}
    }
    static final class Cursor implements AutoCloseable {
        final DataInputStream in; Item item;
        Cursor(Path p) throws IOException {in=new DataInputStream(new BufferedInputStream(Files.newInputStream(p)));advance();}
        void advance() throws IOException {
            int first=in.read(); if(first<0){item=null;return;}
            int len=(first<<24)|(in.readUnsignedByte()<<16)|(in.readUnsignedByte()<<8)|in.readUnsignedByte();
            if(len<0)throw new IOException("Invalid run record length");
            byte[] b=new byte[len];in.readFully(b);item=new Item(new String(b,StandardCharsets.UTF_8));
            int n=in.readInt();for(int i=0;i<n;i++)item.frequencies.put(in.readInt(),in.readLong());
        }
        public void close() throws IOException {in.close();}
    }
    static void write(DataOutputStream out,Item item) throws IOException {
        byte[] b=item.value.getBytes(StandardCharsets.UTF_8);out.writeInt(b.length);out.write(b);
        out.writeInt(item.frequencies.size());for(Map.Entry<Integer,Long> e:item.frequencies.entrySet()){out.writeInt(e.getKey());out.writeLong(e.getValue());}
    }
    interface Sink {void accept(Item item) throws Exception;}
    // Algorithm 9: collect all current minimum values. Empty queue checked BEFORE peek.
    static Item collectNextSets(PriorityQueue<Cursor> queue) throws IOException {
        Item result=new Item(queue.peek().item.value);
        do {Cursor c=queue.remove();for(Map.Entry<Integer,Long> e:c.item.frequencies.entrySet())result.frequencies.merge(e.getKey(),e.getValue(),Math::addExact);
            c.advance();if(c.item!=null)queue.add(c);
        } while(!queue.isEmpty() && queue.peek().item.value.equals(result.value));
        return result;
    }
    static void merge(List<Path> paths,Sink sink) throws Exception {
        List<Cursor> all=new ArrayList<>();PriorityQueue<Cursor> q=new PriorityQueue<>(Comparator.comparing(c->c.item.value));
        try {for(Path p:paths){Cursor c=new Cursor(p);all.add(c);if(c.item!=null)q.add(c);}while(!q.isEmpty())sink.accept(collectNextSets(q));}
        finally {for(Cursor c:all)c.close();}
    }
    // Algorithm 8: streamed merge; remove only successfully consumed temporary files.
    static Path mergeLists(List<Path> paths,Path repo) throws Exception {
        Path out=Files.createTempFile(repo,"merge-",".bin");
        try(DataOutputStream d=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out)))) {merge(paths,item->write(d,item));}
        for(Path p:paths)Files.delete(p);return out;
    }
    static void reduce(List<Path> lists,int k,Path repo,boolean single) throws Exception {
        while(single ? lists.size()>1 : lists.size()>=k) {
            int count=Math.min(k,lists.size());List<Path> group=new ArrayList<>(lists.subList(0,count));
            Path p=mergeLists(group,repo);lists.subList(0,count).clear();lists.add(p);
        }
    }
    static long initDS(Engine engine,Input input,Path repo,int k,int runEntries) throws Exception {
        if(k<2 || runEntries<1)throw new IllegalArgumentException("fan-in >= 2 and run-entries >= 1 required");
        Files.createDirectories(repo);int m=engine.header.size();
        List<TreeMap<String,Long>> buffer=new ArrayList<>();List<List<Path>> runs=new ArrayList<>();
        for(int a=0;a<m;a++){buffer.add(new TreeMap<>());runs.add(new ArrayList<>());}
        int entries=0;long rows=0,bytes=0;List<String> row;
        while((row=input.next())!=null){rows++;for(int a=0;a<m;a++){String v=row.get(a);if(engine.ignored(v))continue;
            TreeMap<String,Long> column=buffer.get(a);Long prior=column.putIfAbsent(v,1L);
            if(prior==null){entries++;bytes+=64L+2L*v.length();}else column.put(v,Math.addExact(prior,1));
            if(entries>=runEntries || bytes>=64L*1024*1024){flush(buffer,runs,repo);entries=0;bytes=0;}
        }}
        flush(buffer,runs,repo);
        List<Path> lists=new ArrayList<>();for(List<Path> column:runs){reduce(column,k,repo,true);lists.addAll(column);}
        reduce(lists,k,repo,false);
        // Algorithm 7 lines 3-10: final merge -> cluster and Gen Recs.
        long[] values={0};
        merge(lists,item->{long[] f=new long[m];BitSet c=new BitSet(m);for(Map.Entry<Integer,Long> e:item.frequencies.entrySet()){c.set(e.getKey());f[e.getKey()]=e.getValue();}engine.store.add(item.value,engine.clusterId(c),f);
            if(++values[0]%10000==0)System.out.println("[exactIND] initialization built values="+values[0]);});
        for(Path p:lists)Files.delete(p);return rows;
    }
    private static void flush(List<TreeMap<String,Long>> buffer,List<List<Path>> runs,Path repo) throws IOException {
        for(int a=0;a<buffer.size();a++){TreeMap<String,Long> values=buffer.get(a);if(values.isEmpty())continue;
            Path p=Files.createTempFile(repo,"column-"+a+"-",".bin");
            try(DataOutputStream d=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(p)))) {for(Map.Entry<String,Long> e:values.entrySet()){Item item=new Item(e.getKey());item.frequencies.put(a,e.getValue());write(d,item);}}
            runs.get(a).add(p);values.clear();
        }
    }
}
