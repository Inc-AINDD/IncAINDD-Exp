package research.exactind;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.sql.*;
import org.apache.commons.csv.*;
import static org.junit.Assert.*;

public class EngineTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    private Path dir(){return temp.getRoot().toPath();}
    private List<String> header(int n){List<String> h=new ArrayList<>();for(int i=0;i<n;i++)h.add("C"+i);return h;}
    private Path csv(String name,List<String> h,List<List<String>> rows,boolean escape) throws Exception {
        Path p=dir().resolve(name);try(CSVPrinter out=new CSVPrinter(Files.newBufferedWriter(p,StandardCharsets.UTF_8),CSVFormat.RFC4180)) {
            out.printRecord(h);for(List<String> row:rows){List<String> values=new ArrayList<>();for(String v:row)values.add(escape?v.replace("\\","\\\\"):v);out.printRecord(values);}}
        return p;
    }
    private Set<String> actual(Engine e){Set<String> s=new TreeSet<>();for(int[] p:e.derive())s.add(p[0]+":"+p[1]);return s;}
    private Set<String> oracle(List<List<String>> data,int m,boolean ignoreEmpty){
        List<Set<String>> cols=new ArrayList<>();for(int a=0;a<m;a++)cols.add(new HashSet<>());
        for(List<String> row:data)for(int a=0;a<m;a++)if(!ignoreEmpty||!row.get(a).isEmpty())cols.get(a).add(row.get(a));
        Set<String> out=new TreeSet<>();for(int a=0;a<m;a++)for(int b=0;b<m;b++)if(a!=b&&cols.get(b).containsAll(cols.get(a)))out.add(a+":"+b);return out;
    }
    private void invariant(Engine e,List<List<String>> data) throws Exception {
        assertEquals(oracle(data,e.header.size(),true),actual(e));
        Map<String,long[]> expected=new HashMap<>();for(List<String> row:data)for(int a=0;a<row.size();a++)if(!row.get(a).isEmpty())expected.computeIfAbsent(row.get(a),k->new long[e.header.size()])[a]++;
        Set<Long> active=new HashSet<>();int n=0;
        try(Statement s=e.store.db.createStatement();ResultSet r=s.executeQuery("SELECT * FROM gen")){
            while(r.next()){n++;String v=r.getString("v");long[] f=new long[e.header.size()];for(int a=0;a<f.length;a++)f[a]=r.getLong("f"+a);assertArrayEquals(expected.get(v),f);BitSet cluster=new BitSet();for(int a=0;a<f.length;a++)if(f[a]>0)cluster.set(a);assertEquals(cluster,e.acRecs.get(r.getLong("cid")));active.add(r.getLong("cid"));}
        }assertEquals(expected.size(),n);assertEquals(active,e.acRecs.keySet());
    }
    @Test public void paperExample() throws Exception {
        List<List<String>> rows=new ArrayList<>(Arrays.asList(Arrays.asList("a","a","f","a"),Arrays.asList("b","b","e","a"),Arrays.asList("b","c","f","c"),Arrays.asList("d","d","f","c")));
        Path p=csv("base.csv",header(4),rows,false);
        try(Input in=new Input(p,false);Engine e=new Engine(dir().resolve("state"),in.header,true)){
            e.initialize(in,dir().resolve("runs"),2,2);invariant(e,rows);assertEquals(new TreeSet<>(Arrays.asList("0:1","3:1")),actual(e));
            List<String> inserted=Arrays.asList("c","c","e","e");e.updateTuple(inserted,true);rows.add(inserted);invariant(e,rows);assertEquals(new TreeSet<>(Arrays.asList("0:1","1:0")),actual(e));
            e.updateTuple(inserted,false);rows.remove(rows.size()-1);List<String> removed=rows.remove(1);e.updateTuple(removed,false);invariant(e,rows);assertEquals(Collections.singleton("3:1"),actual(e));e.checkpoint();
        }
    }
    @Test public void fullCountUntilClusterExhaustion() throws Exception {
        List<List<String>> rows=new ArrayList<>();for(int i=0;i<2000;i++)rows.add(Arrays.asList("unique"+i,"unique"+i));
        Path p=csv("cluster.csv",header(2),rows,false);
        try(Input in=new Input(p,false);Engine e=new Engine(dir().resolve("cluster-state"),in.header,true)){
            e.initialize(in,dir().resolve("cluster-runs"),8,500);e.checkpoint();
            for(int i=0;i<500;i++)e.updateTuple(rows.get(i),false);
            assertEquals(500,e.store.calls("count_cluster"));
            invariant(e,new ArrayList<>(rows.subList(500,rows.size())));
            for(int i=500;i<rows.size();i++)e.updateTuple(rows.get(i),false);
            assertEquals(2000,e.store.calls("count_cluster"));invariant(e,Collections.emptyList());
        }
    }
    @Test public void insertionUsesSqlIncrementWithoutFrequencyRead() throws Exception {
        try(Engine e=new Engine(dir().resolve("sql-state"),header(2),true)){
            e.updateTuple(Arrays.asList("a","a"),true);e.updateTuple(Arrays.asList("a","a"),true);
            assertEquals(0,e.store.calls("get_freqs"));assertEquals(1,e.store.calls("increment"));
            invariant(e,Arrays.asList(Arrays.asList("a","a"),Arrays.asList("a","a")));
        }
    }
    @Test public void randomUpdatesAgainstFullRediscovery() throws Exception {
        Random random=new Random(20261101);int m=7;List<List<String>> rows=new ArrayList<>();for(int i=0;i<50;i++)rows.add(randomRow(random,m));
        Path p=csv("random.csv",header(m),rows,false);
        try(Input in=new Input(p,false);Engine e=new Engine(dir().resolve("random-state"),in.header,true)){
            e.initialize(in,dir().resolve("random-runs"),3,9);invariant(e,rows);
            for(int i=0;i<1000;i++){if(rows.isEmpty()||random.nextBoolean()){List<String> row=randomRow(random,m);e.updateTuple(row,true);rows.add(row);}else e.updateTuple(rows.remove(random.nextInt(rows.size())),false);invariant(e,rows);}
            while(!rows.isEmpty()){e.updateTuple(rows.remove(0),false);invariant(e,rows);}assertEquals(m*(m-1),e.derive().size());
        }
    }
    private List<String> randomRow(Random r,int m){List<String> row=new ArrayList<>();for(int a=0;a<m;a++){int n=r.nextInt(8);row.add(n==0?"":"v"+n);}return row;}
    @Test public void longTextCsvAndEscapes() throws Exception {
        String longValue="汉😀\"\\\n".repeat(12000);List<List<String>> rows=Arrays.asList(Arrays.asList(longValue,longValue,"a,b"),Arrays.asList("x\\\"","x\\\"","line\r\nnext"));
        Path p=csv("long.csv",header(3),rows,true);try(Input in=new Input(p,true);Engine e=new Engine(dir().resolve("long-state"),in.header,true)){
            e.initialize(in,dir().resolve("long-runs"),2,1);invariant(e,rows);e.updateTuple(rows.get(0),false);invariant(e,Collections.singletonList(rows.get(1)));}
    }
    @Test public void emptyInitializationAndInvalidDeletion() throws Exception {
        Path p=csv("empty.csv",header(2),Collections.emptyList(),false);try(Input in=new Input(p,false);Engine e=new Engine(dir().resolve("empty-state"),in.header,true)){
            e.initialize(in,dir().resolve("empty-runs"),2,1);assertEquals(2,e.derive().size());e.updateTuple(Arrays.asList("a",""),true);assertEquals(Collections.singleton("1:0"),actual(e));
            try{e.updateTuple(Arrays.asList("z",""),false);fail();}catch(IllegalArgumentException expected){}
            try{e.derive();fail();}catch(IllegalStateException expected){}
        }
    }
    @Test public void scheduleAndPersistentState() throws Exception {
        List<String> h=header(2);Path base=csv("initial.csv",h,Collections.singletonList(Arrays.asList("a","a")),false);
        csv("insert.csv",h,Collections.singletonList(Arrays.asList("b","c")),false);csv("delete.csv",h,Collections.singletonList(Arrays.asList("a","a")),false);
        Path schedule=csv("schedule.csv",Arrays.asList("round","operation","file"),Arrays.asList(Arrays.asList("01","INSERT","insert.csv"),Arrays.asList("01","DELETE","delete.csv")),false);
        Path output=dir().resolve("output"),state=dir().resolve("persist-state");Main.run(base,schedule,state,output,false,true,2,1,"base.csv");
        assertTrue(Files.exists(output.resolve("SUCCESS")));assertEquals(2,Files.readAllLines(output.resolve("000_initial.txt")).size());assertEquals(0,Files.size(output.resolve("002_01_delete.txt")));
        Map<String,Double> totals=new HashMap<>();
        try(CSVParser p=CSVParser.parse(output.resolve("per_tuple_timings.csv").toFile(),StandardCharsets.UTF_8,CSVFormat.RFC4180.withFirstRecordAsHeader())){
            for(CSVRecord r:p){double algorithm=Double.parseDouble(r.get("algorithm_s")),commit=Double.parseDouble(r.get("commit_s")),total=Double.parseDouble(r.get("total_s"));
                assertEquals(algorithm+commit,total,1e-9);totals.merge(r.get("step"),total,Double::sum);}
        }
        try(CSVParser p=CSVParser.parse(output.resolve("timings.csv").toFile(),StandardCharsets.UTF_8,CSVFormat.RFC4180.withFirstRecordAsHeader())){
            for(CSVRecord r:p)if(!r.get("operation").equals("INITIAL")){
                double total=totals.get(r.get("step"));assertEquals(total,Double.parseDouble(r.get("update_ms"))/1000,1e-9);
                assertEquals(total/Long.parseLong(r.get("rows")),Double.parseDouble(r.get("avg_update_s")),1e-9);}
        }
        assertTrue(Files.exists(output.resolve("run_metadata.properties")));
        try(Connection c=DriverManager.getConnection("jdbc:h2:file:"+state.resolve("generator").toString().replace('\\','/'),"sa","");Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT COUNT(*) FROM gen")){r.next();assertEquals(2,r.getInt(1));}
        try{Main.run(base,schedule,state,output,false,true,2,1,"base.csv");fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void metanomeEntryPoint() throws Exception {
        MetanomeAlgorithm algorithm=new MetanomeAlgorithm();
        algorithm.setRelationalInputConfigurationValue("INPUTS",new de.metanome.algorithm_integration.input.RelationalInputGenerator(){
            public de.metanome.algorithm_integration.input.RelationalInput generateNewCopy(){return new de.metanome.algorithm_integration.input.RelationalInput(){
                boolean consumed=false;
                public boolean hasNext(){return !consumed;}
                public List<String> next(){consumed=true;return Arrays.asList("a\\\"","a\\\"");}
                public int numberOfColumns(){return 2;}
                public String relationName(){return "initial.csv";}
                public List<String> columnNames(){return header(2);}
                public void close(){}
            };}
            public void close(){}
        });
        algorithm.setStringConfigurationValue("STATE_DIRECTORY",dir().resolve("platform-state").toString());
        algorithm.setStringConfigurationValue("OUTPUT_DIRECTORY",dir().resolve("platform-output").toString());
        List<de.metanome.algorithm_integration.results.InclusionDependency> results=new ArrayList<>();
        algorithm.setResultReceiver(new de.metanome.algorithm_integration.result_receiver.InclusionDependencyResultReceiver(){
            public void receiveResult(de.metanome.algorithm_integration.results.InclusionDependency result){results.add(result);}
            public Boolean acceptedResult(de.metanome.algorithm_integration.results.InclusionDependency result){return true;}
        });
        algorithm.execute();assertEquals(2,results.size());
        assertEquals("[initial.csv.C0][=[initial.csv.C1]",results.get(0).toString());
    }
    private de.metanome.algorithm_integration.input.RelationalInputGenerator generator(List<List<String>> rows){
        return generator(rows,"base.csv");
    }
    private de.metanome.algorithm_integration.input.RelationalInputGenerator generator(List<List<String>> rows,String name){
        return new de.metanome.algorithm_integration.input.RelationalInputGenerator(){
            public de.metanome.algorithm_integration.input.RelationalInput generateNewCopy(){return new de.metanome.algorithm_integration.input.RelationalInput(){
                final Iterator<List<String>> iterator=rows.iterator();
                public boolean hasNext(){return iterator.hasNext();}
                public List<String> next(){return iterator.next();}
                public int numberOfColumns(){return 2;}
                public String relationName(){return name;}
                public List<String> columnNames(){return header(2);}
                public void close(){}
            };}
            public void close(){}
        };
    }
    @Test public void metanomeOptionalUpdateCombinations() throws Exception {
        for(int mask=0;mask<4;mask++){
            MetanomeAlgorithm a=new MetanomeAlgorithm();
            a.setBooleanConfigurationValue("HAS_DELETE",(mask&1)!=0);
            a.setBooleanConfigurationValue("HAS_INSERT",(mask&2)!=0);
            List<List<String>> data=new ArrayList<>(Arrays.asList(Arrays.asList("a","a"),Arrays.asList("b","c")));
            List<String> deleted=Arrays.asList("b","c"),inserted=Arrays.asList("d","a");
            List<de.metanome.algorithm_integration.input.RelationalInputGenerator> inputs=new ArrayList<>();inputs.add(generator(data));
            if((mask&1)!=0)inputs.add(generator(Collections.singletonList(deleted),"delete.csv"));
            if((mask&2)!=0)inputs.add(generator(Collections.singletonList(inserted),"insert.csv"));
            a.setRelationalInputConfigurationValue("INPUTS",inputs.toArray(new de.metanome.algorithm_integration.input.RelationalInputGenerator[0]));
            Path output=dir().resolve("combination-output-"+mask);
            a.setStringConfigurationValue("STATE_DIRECTORY",dir().resolve("combination-state-"+mask).toString());
            a.setStringConfigurationValue("OUTPUT_DIRECTORY",output.toString());
            Set<String> result=new TreeSet<>();
            a.setResultReceiver(new de.metanome.algorithm_integration.result_receiver.InclusionDependencyResultReceiver(){
                public void receiveResult(de.metanome.algorithm_integration.results.InclusionDependency r){result.add(r.toString());}
                public Boolean acceptedResult(de.metanome.algorithm_integration.results.InclusionDependency r){return true;}
            });
            a.execute();
            if((mask&1)!=0)data.remove(deleted);if((mask&2)!=0)data.add(inserted);
            Set<String> expected=new TreeSet<>();for(String pair:oracle(data,2,true)){String[] sides=pair.split(":");expected.add("[base.csv.C"+sides[0]+"][=[base.csv.C"+sides[1]+"]");}assertEquals(expected,result);
            List<String> metrics=Files.readAllLines(output.resolve("timings.csv"));
            assertEquals(2+Integer.bitCount(mask),metrics.size());
            if(mask==3){assertTrue(metrics.get(2).contains("DELETE"));assertTrue(metrics.get(3).contains("INSERT"));}
        }
    }
    @Test public void metanomeInputCardinality() throws Exception {
        MetanomeAlgorithm a=new MetanomeAlgorithm();
        for(de.metanome.algorithm_integration.configuration.ConfigurationRequirement<?> r:a.getConfigurationRequirements()){
            assertNotEquals("DELETE",r.getIdentifier());assertNotEquals("INSERT",r.getIdentifier());
            assertNotEquals("SCHEDULE_CSV",r.getIdentifier());
            assertNotEquals("UPDATE_MODE",r.getIdentifier());
        }
        try{a.setRelationalInputConfigurationValue("INPUTS");fail();}catch(de.metanome.algorithm_integration.AlgorithmConfigurationException expected){}
        try{a.setRelationalInputConfigurationValue("INSERT",generator(Collections.emptyList()),generator(Collections.emptyList()));fail();}catch(de.metanome.algorithm_integration.AlgorithmConfigurationException expected){}
    }
    @Test public void checkboxesRejectWrongFileCountBeforeOpeningInputs() throws Exception {
        for(int mask=0;mask<4;mask++)for(int count=1;count<=3;count++){
            if(count==1+Integer.bitCount(mask))continue;
            MetanomeAlgorithm a=new MetanomeAlgorithm();
            a.setBooleanConfigurationValue("HAS_DELETE",(mask&1)!=0);
            a.setBooleanConfigurationValue("HAS_INSERT",(mask&2)!=0);
            de.metanome.algorithm_integration.input.RelationalInputGenerator[] inputs=new de.metanome.algorithm_integration.input.RelationalInputGenerator[count];
            Arrays.fill(inputs,generator(Collections.emptyList()));a.setRelationalInputConfigurationValue("INPUTS",inputs);
            a.setResultReceiver(new de.metanome.algorithm_integration.result_receiver.InclusionDependencyResultReceiver(){
                public void receiveResult(de.metanome.algorithm_integration.results.InclusionDependency r){fail("Must not emit results");}
                public Boolean acceptedResult(de.metanome.algorithm_integration.results.InclusionDependency r){return true;}
            });
            try{a.execute();fail("Expected count validation");}catch(de.metanome.algorithm_integration.AlgorithmExecutionException expected){assertTrue(expected.getMessage().contains("files, received"));}
        }
    }
}
