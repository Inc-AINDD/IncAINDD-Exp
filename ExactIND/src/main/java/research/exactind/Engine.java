package research.exactind;

import java.nio.file.*;
import java.util.*;

/** Independent exact unary IND engine following Shaabani & Meinel Algorithms 1-9. */
public final class Engine implements AutoCloseable {
    public static final class TupleTiming {
        public final long algorithmNs,commitNs;
        TupleTiming(long algorithmNs,long commitNs){this.algorithmNs=algorithmNs;this.commitNs=commitNs;}
        public long totalNs(){return algorithmNs+commitNs;}
    }
    public static final class UpdateStats {
        public long rows,totalAlgorithmNs,totalCommitNs,minNs=Long.MAX_VALUE,maxNs;
        void add(TupleTiming timing){long total=timing.totalNs();rows++;totalAlgorithmNs+=timing.algorithmNs;totalCommitNs+=timing.commitNs;minNs=Math.min(minNs,total);maxNs=Math.max(maxNs,total);}
        public long totalNs(){return totalAlgorithmNs+totalCommitNs;}
        public double averageSeconds(){return rows==0?0:totalNs()/1_000_000_000d/rows;}
    }
    @FunctionalInterface public interface TimingSink {void accept(long row,TupleTiming timing) throws Exception;}
    final Store store;
    public final List<String> header;
    final Map<Long,BitSet> acRecs=new HashMap<>();
    private final Map<BitSet,Long> clusterIds=new HashMap<>();
    private final Map<String,Long> valCache=new HashMap<>();
    private final Map<Long,Long> countCache=new HashMap<>();
    private long nextCid=1;
    private final boolean ignoreEmpty;
    private boolean failed;
    public Engine(Path state,List<String> header,boolean ignoreEmpty) throws Exception {
        if(Files.exists(state))throw new IllegalArgumentException("State directory already exists; use a NEW directory: "+state);
        Files.createDirectories(state);this.header=Collections.unmodifiableList(new ArrayList<>(header));this.ignoreEmpty=ignoreEmpty;
        store=new Store(state.resolve("generator"),header.size());
    }
    boolean ignored(String v){return v==null || (ignoreEmpty && v.isEmpty());}
    long clusterId(BitSet c){Long id=clusterIds.get(c);if(id!=null)return id;BitSet copy=(BitSet)c.clone();long cid=nextCid++;clusterIds.put(copy,cid);acRecs.put(cid,copy);return cid;}
    // Algorithm 2: cache lookup, database fallback, CountCache initialized to a lower bound.
    private Long getClusterID(String value) throws Exception {
        Long cid=valCache.get(value);if(cid==null){cid=store.getCID(value);if(cid!=null){valCache.put(value,cid);countCache.put(cid,1L);}}return cid;
    }
    private void increase(long cid){countCache.merge(cid,1L,Math::addExact);}
    // Boundary completion: counters cannot be negative. A zero forces Algorithm 5's DB query.
    // The paper does not define decrement on zero after an earlier init(cid,1) reset.
    private void decrease(long cid){long n=countCache.getOrDefault(cid,0L);countCache.put(cid,Math.max(0,n-1));}
    // Algorithm 5: consult external Gen Recs when cache cannot establish non-emptiness.
    private void handleDeletingCluster(long cid) throws Exception {
        Long cached=countCache.get(cid);long vc=cached==null?0:cached;
        if(vc==0)vc=store.count(cid);
        if(vc==0){BitSet c=acRecs.remove(cid);clusterIds.remove(c);countCache.remove(cid);}
        else if(cached==null)countCache.put(cid,vc);
    }

    private void handleInsert(String v,BitSet delta) throws Exception {
        Long cid=getClusterID(v);if(cid==null)handleInsertingNewValue(v,delta);else handleInsertingExistingValue(v,delta,cid);
    }

    private void handleInsertingNewValue(String v,BitSet delta) throws Exception {
        long cid=clusterId(delta);increase(cid);valCache.put(v,cid);long[] f=new long[header.size()];
        for(int a=delta.nextSetBit(0);a>=0;a=delta.nextSetBit(a+1))f[a]=1;store.add(v,cid,f);
    }

    private void handleInsertingExistingValue(String v,BitSet delta,long cid) throws Exception {
        BitSet c=acRecs.get(cid),updated=(BitSet)c.clone();updated.or(delta);
        if(updated.equals(c)){store.increment(v,delta,null);return;}
        long target=clusterId(updated);increase(target);store.increment(v,delta,target);valCache.put(v,target);decrease(cid);handleDeletingCluster(cid);
    }

    private void handleDelete(String v,BitSet delta) throws Exception {
        Long cid=getClusterID(v);if(cid==null)throw new IllegalArgumentException("Deletion value absent");
        BitSet c=acRecs.get(cid),updated=(BitSet)c.clone();Store.Record r=store.get(v,delta);
        for(int a=delta.nextSetBit(0);a>=0;a=delta.nextSetBit(a+1)){
            if(r.f[a]<=0)throw new IllegalArgumentException("Deletion frequency is zero at column "+header.get(a));
            if(r.f[a]==1)updated.clear(a);r.f[a]--;
        }
        if(updated.equals(c)){store.decrement(r,delta,null);return;}
        if(updated.isEmpty()){store.remove(r);valCache.remove(v);}
        else {long target=clusterId(updated);increase(target);valCache.put(v,target);store.decrement(r,delta,target);}
        decrease(cid);handleDeletingCluster(cid);
    }
    public long initialize(Input input,Path repository,int fanIn,int runEntries) throws Exception {
        requireHealthy();try{return Initializer.initDS(this,input,repository,fanIn,runEntries);}catch(Exception e){failed=true;throw e;}
    }
    /** Section 4: one tuple -> distinct values and their sets of tuple attributes. */
    public TupleTiming updateTuple(List<String> tuple,boolean insert) throws Exception {
        requireHealthy();long started=System.nanoTime();try {
            if(tuple.size()!=header.size())throw new IllegalArgumentException("Column count mismatch");
            Map<String,BitSet> delta=new LinkedHashMap<>();for(int a=0;a<tuple.size();a++){String v=tuple.get(a);if(!ignored(v))delta.computeIfAbsent(v,x->new BitSet()).set(a);}
            for(Map.Entry<String,BitSet> e:delta.entrySet())if(insert)handleInsert(e.getKey(),e.getValue());else handleDelete(e.getKey(),e.getValue());
            long algorithmNs=System.nanoTime()-started,commitStarted=System.nanoTime();store.commit();
            return new TupleTiming(algorithmNs,System.nanoTime()-commitStarted);
        }catch(Exception e){failed=true;throw e;}
    }
    public UpdateStats update(Input input,boolean insert,TimingSink sink) throws Exception {
        requireHealthy();if(!header.equals(input.header))throw new IllegalArgumentException("Update header/order differs from initial input");
        UpdateStats stats=new UpdateStats();long last=System.nanoTime();List<String> row;while((row=input.next())!=null){TupleTiming timing=updateTuple(row,insert);stats.add(timing);if(sink!=null)sink.accept(stats.rows,timing);long now=System.nanoTime();if(stats.rows%10000==0||now-last>=5_000_000_000L){System.out.println("[exactIND] "+(insert?"INSERT":"DELETE")+" processed rows="+stats.rows);last=now;}}return stats;
    }
    /** Lemma 1. Empty source columns use vacuous inclusion; reflexive INDs excluded. */
    public List<int[]> derive() {
        requireHealthy();List<int[]> out=new ArrayList<>();int m=header.size();
        for(int a=0;a<m;a++){BitSet intersection=new BitSet(m);intersection.set(0,m);for(BitSet c:acRecs.values())if(c.get(a))intersection.and(c);
            intersection.clear(a);for(int b=intersection.nextSetBit(0);b>=0;b=intersection.nextSetBit(b+1))out.add(new int[]{a,b});}
        return out;
    }
    public void checkpoint() throws Exception {requireHealthy();store.checkpoint(header,acRecs);}
    private void requireHealthy(){if(failed)throw new IllegalStateException("Engine failed; discard this run");}
    @Override public void close() throws Exception {store.close();}
}
