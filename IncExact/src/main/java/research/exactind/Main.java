package research.exactind;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.csv.*;


public final class Main {
    public static void main(String[] args) throws Exception {
        if(args.length==0){System.out.println("java -jar exact-ind-1.2.0.jar --initial base.csv --schedule updates.csv --state NEW_DIR --output NEW_DIR [--backslash-escape true|false] [--ignore-empty true|false] [--fan-in 32] [--run-entries 100000] [--relation NAME]");return;}
        Map<String,String> options=new HashMap<>();for(int i=0;i<args.length;i+=2){if(i+1==args.length)throw new IllegalArgumentException("Missing option value");options.put(args[i],args[i+1]);}
        Set<String> allowed=new HashSet<>(Arrays.asList("--initial","--schedule","--state","--output","--backslash-escape","--ignore-empty","--fan-in","--run-entries","--relation"));
        for(String key:options.keySet())if(!allowed.contains(key))throw new IllegalArgumentException("Unknown option: "+key);
        Path initial=Paths.get(required(options,"--initial")).toAbsolutePath();Path schedule=Paths.get(required(options,"--schedule")).toAbsolutePath();
        Path state=Paths.get(required(options,"--state"));Path output=Paths.get(required(options,"--output"));
        boolean escape=bool(options,"--backslash-escape",true), ignoreEmpty=bool(options,"--ignore-empty",true);
        int fanIn=Integer.parseInt(options.getOrDefault("--fan-in","32")),runEntries=Integer.parseInt(options.getOrDefault("--run-entries","100000"));
        String relation=options.getOrDefault("--relation",initial.getFileName().toString());
        run(initial,schedule,state,output,escape,ignoreEmpty,fanIn,runEntries,relation);
    }
    private static String required(Map<String,String> args,String k){if(!args.containsKey(k))throw new IllegalArgumentException("Required: "+k);return args.get(k);}
    private static boolean bool(Map<String,String> args,String k,boolean fallback){String s=args.getOrDefault(k,Boolean.toString(fallback));if(!s.equals("true")&&!s.equals("false"))throw new IllegalArgumentException(k+" requires true/false");return Boolean.parseBoolean(s);}
    static final class Event {String round,operation;Path path;Event(String r,String o,Path p){round=r;operation=o;path=p;}}
    static List<Event> schedule(Path path) throws Exception {
        List<Event> events=new ArrayList<>();try(Input in=new Input(path,false)) {
            if(!in.header.equals(Arrays.asList("round","operation","file")))throw new IllegalArgumentException("Schedule header must be round,operation,file");
            List<String> r;while((r=in.next())!=null){String op=r.get(1).toUpperCase(Locale.ROOT);if(!op.equals("INSERT")&&!op.equals("DELETE"))throw new IllegalArgumentException("Bad operation: "+op);
                if(!r.get(0).matches("[A-Za-z0-9_-]+"))throw new IllegalArgumentException("Invalid round label");Path file=path.getParent().resolve(r.get(2)).normalize();if(!Files.isRegularFile(file))throw new FileNotFoundException(file.toString());events.add(new Event(r.get(0),op,file));}
        }return events;
    }
    public static void run(Path initial,Path schedule,Path state,Path output,boolean escape,boolean ignoreEmpty,int fanIn,int runEntries,String relation) throws Exception {
        List<Event> events=schedule(schedule.toAbsolutePath());
        if(Files.exists(output))throw new IllegalArgumentException("Output directory already exists: "+output);
        if(Files.exists(state))throw new IllegalArgumentException("State directory already exists: "+state);

        try(Input base=new Input(initial,escape)){for(Event ev:events)try(Input in=new Input(ev.path,escape)){if(!base.header.equals(in.header))throw new IllegalArgumentException("Header/order mismatch: "+ev.path);}}
        Files.createDirectories(output);
        try(Input base=new Input(initial,escape);Engine engine=new Engine(state,base.header,ignoreEmpty);
            CSVPrinter metrics=new CSVPrinter(Files.newBufferedWriter(output.resolve("timings.csv"),StandardCharsets.UTF_8),CSVFormat.RFC4180);
            CSVPrinter tupleMetrics=new CSVPrinter(Files.newBufferedWriter(output.resolve("per_tuple_timings.csv"),StandardCharsets.UTF_8),CSVFormat.RFC4180)) {
            metrics.printRecord("step","round","operation","rows","update_ms","avg_update_s","avg_algorithm_s","avg_commit_s","min_update_s","max_update_s","checkpoint_ms","derive_ms","write_ms","ind_count");
            Properties metadata=new Properties();metadata.setProperty("version","1.2.0");metadata.setProperty("java.version",System.getProperty("java.version"));
            metadata.setProperty("os.name",System.getProperty("os.name"));metadata.setProperty("os.arch",System.getProperty("os.arch"));
            metadata.setProperty("max_heap_bytes",Long.toString(Runtime.getRuntime().maxMemory()));metadata.setProperty("available_processors",Integer.toString(Runtime.getRuntime().availableProcessors()));
            metadata.setProperty("database",engine.store.db.getMetaData().getDatabaseProductName()+" "+engine.store.db.getMetaData().getDatabaseProductVersion());
            metadata.setProperty("transaction_policy","one commit per update tuple; implementation assumption, not specified in paper");
            metadata.setProperty("cache_policy","Algorithm 2 reset=1; Algorithm 5 refill only absent entry; zero decrement saturates as correctness guard");
            metadata.setProperty("columns",Integer.toString(base.header.size()));metadata.setProperty("ignore_empty",Boolean.toString(ignoreEmpty));metadata.setProperty("initial_source",initial.toString());
            metadata.setProperty("schedule_source",schedule.toString());metadata.setProperty("fan_in",Integer.toString(fanIn));metadata.setProperty("run_entries",Integer.toString(runEntries));
            try(Writer w=Files.newBufferedWriter(output.resolve("run_metadata.properties"),StandardCharsets.UTF_8)){metadata.store(w,"Reference implementation; timings are measured, not calibrated to paper");}
            tupleMetrics.printRecord("step","round","operation","row","algorithm_s","commit_s","total_s");
            System.out.println("[exactIND] INITIAL started");
            long start=System.nanoTime();long rows=engine.initialize(base,state.resolve("repository"),fanIn,runEntries);long elapsed=System.nanoTime()-start;
            finish(engine,output,"000_initial",relation,metrics,0,"initial","INITIAL",rows,elapsed,null);
            int step=0;for(Event ev:events){step++;final int eventStep=step;System.out.println("[exactIND] "+ev.operation+" started; round="+ev.round);
                Engine.UpdateStats stats;try(Input in=new Input(ev.path,escape)){stats=engine.update(in,ev.operation.equals("INSERT"),(row,timing)->{
                    tupleMetrics.printRecord(eventStep,ev.round,ev.operation,row,timing.algorithmNs/1e9,timing.commitNs/1e9,timing.totalNs()/1e9);});}
                tupleMetrics.flush();String label=String.format(Locale.ROOT,"%03d_%s_%s",step,ev.round,ev.operation.toLowerCase(Locale.ROOT));
                finish(engine,output,label,relation,metrics,step,ev.round,ev.operation,stats.rows,stats.totalNs(),stats);
            }
        }
        Files.writeString(output.resolve("SUCCESS"),"All events processed successfully.\n",StandardCharsets.UTF_8);
    }
    static void finish(Engine engine,Path output,String label,String relation,CSVPrinter metrics,int step,String round,String operation,long rows,long updateNs,Engine.UpdateStats stats) throws Exception {
        System.out.println("[exactIND] "+label+" checkpoint started");
        long t=System.nanoTime();engine.checkpoint();long checkpointNs=System.nanoTime()-t;
        System.out.println("[exactIND] "+label+" checkpoint complete; deriving results");
        t=System.nanoTime();List<int[]> inds=engine.derive();long deriveNs=System.nanoTime()-t;t=System.nanoTime();
        try(BufferedWriter txt=Files.newBufferedWriter(output.resolve(label+".txt"),StandardCharsets.UTF_8);
            CSVPrinter csv=new CSVPrinter(Files.newBufferedWriter(output.resolve(label+".csv"),StandardCharsets.UTF_8),CSVFormat.RFC4180)) {
            csv.printRecord("dependent","referenced");for(int[] pair:inds){String a=engine.header.get(pair[0]),b=engine.header.get(pair[1]);
                txt.write("["+relation+"."+a+"][=["+relation+"."+b+"]");txt.newLine();csv.printRecord(a,b);}
        }
        long writeNs=System.nanoTime()-t;
        Object avg=stats==null?"":stats.averageSeconds(),avgAlgorithm=stats==null||rows==0?"":stats.totalAlgorithmNs/1e9/rows,avgCommit=stats==null||rows==0?"":stats.totalCommitNs/1e9/rows;
        Object min=stats==null||rows==0?"":stats.minNs/1e9,max=stats==null||rows==0?"":stats.maxNs/1e9;
        metrics.printRecord(step,round,operation,rows,updateNs/1e6,avg,avgAlgorithm,avgCommit,min,max,checkpointNs/1e6,deriveNs/1e6,writeNs/1e6,inds.size());metrics.flush();
        engine.store.report(output,label);
        System.out.println(label+": rows="+rows+", INDs="+inds.size()+", update_ms="+updateNs/1e6);
    }
}
