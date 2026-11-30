package research.exactind;

import de.metanome.algorithm_integration.*;
import de.metanome.algorithm_integration.algorithm_types.*;
import de.metanome.algorithm_integration.configuration.*;
import de.metanome.algorithm_integration.input.*;
import de.metanome.algorithm_integration.result_receiver.*;
import de.metanome.algorithm_integration.results.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.csv.*;


public final class MetanomeAlgorithm implements InclusionDependencyAlgorithm,RelationalInputParameterAlgorithm,StringParameterAlgorithm,BooleanParameterAlgorithm {
    private RelationalInputGenerator initial, deletion, insertion;
    private RelationalInputGenerator[] inputs=new RelationalInputGenerator[0];
    private boolean hasDelete,hasInsert;
    private InclusionDependencyResultReceiver receiver;
    private final Map<String,String> config=new HashMap<>();
    public String getAuthors(){return "Independent reproduction of Shaabani and Meinel (2019)";}
    public String getDescription(){return "Exact unary INDs v1.2.0 reference; Algorithms 1-9, literal count-cache branches, per-tuple timing. Java 11+.";}
    public ArrayList<ConfigurationRequirement<?>> getConfigurationRequirements(){
        ArrayList<ConfigurationRequirement<?>> requirements=new ArrayList<>();
        requirements.add(new ConfigurationRequirementRelationalInput("INPUTS",ConfigurationRequirement.ARBITRARY_NUMBER_OF_VALUES));
        for(String name:Arrays.asList("STATE_DIRECTORY","OUTPUT_DIRECTORY"))requirements.add(new ConfigurationRequirementString(name));
        for(String name:Arrays.asList("HAS_DELETE","HAS_INSERT")){
            ConfigurationRequirementBoolean checkbox=new ConfigurationRequirementBoolean(name);
            checkbox.setDefaultValues(new Boolean[]{false});requirements.add(checkbox);
        }
        return requirements;
    }
    public void setResultReceiver(InclusionDependencyResultReceiver receiver){this.receiver=receiver;}
    public void setRelationalInputConfigurationValue(String key,RelationalInputGenerator... values) throws AlgorithmConfigurationException {
        if(!key.equals("INPUTS"))throw new AlgorithmConfigurationException("Unknown input: "+key);
        if(values==null)values=new RelationalInputGenerator[0];
        if(values.length<1||values.length>3||Arrays.asList(values).contains(null))throw new AlgorithmConfigurationException("INPUTS requires 1 to 3 files");
        inputs=values.clone();
    }
    public void setStringConfigurationValue(String key,String... values) throws AlgorithmConfigurationException {
        if(!Arrays.asList("STATE_DIRECTORY","OUTPUT_DIRECTORY").contains(key)||values.length!=1)throw new AlgorithmConfigurationException("Invalid setting: "+key);config.put(key,values[0]);
    }
    public void setBooleanConfigurationValue(String key,Boolean... values) throws AlgorithmConfigurationException {
        if(!Arrays.asList("HAS_DELETE","HAS_INSERT").contains(key)||values==null||values.length!=1||values[0]==null)throw new AlgorithmConfigurationException("Invalid checkbox: "+key);
        if(key.equals("HAS_DELETE"))hasDelete=values[0];else hasInsert=values[0];
    }
    public void execute() throws AlgorithmExecutionException {
        List<Path> temporary=new ArrayList<>();
        try {
            if(inputs.length==0||receiver==null)throw new IllegalArgumentException("Missing input or result receiver");
            boolean useDelete=hasDelete,useInsert=hasInsert;
            String mode=useDelete?(useInsert?"MIXED":"DELETE"):(useInsert?"INSERT":"INITIAL_ONLY");
            int expected=1+(useDelete?1:0)+(useInsert?1:0);
            if(inputs.length!=expected)throw new IllegalArgumentException("HAS_DELETE="+hasDelete+", HAS_INSERT="+hasInsert+" requires "+expected+" files, received "+inputs.length);
            initial=inputs[0];deletion=useDelete?inputs[1]:null;insertion=useInsert?inputs[useDelete?2:1]:null;
            Set<String> names=new HashSet<>();
            String[] roles=mode.equals("MIXED")?new String[]{"INITIAL","DELETE","INSERT"}:new String[]{"INITIAL",mode};
            for(int i=0;i<inputs.length;i++)try(RelationalInput in=inputs[i].generateNewCopy()){
                String name=in.relationName();System.out.println("[exactIND] INPUTS["+(i+1)+"] -> "+roles[i]+": "+name);
                if(!names.add(name))throw new IllegalArgumentException("Duplicate input relation name: "+name+". Select distinct files with distinct names.");
            }
            if(useDelete&&deletion==null)throw new IllegalArgumentException("DELETE input required for "+mode);
            if(useInsert&&insertion==null)throw new IllegalArgumentException("INSERT input required for "+mode);
            System.out.println("[exactIND] mode="+mode+", bound INITIAL="+(initial!=null)+", DELETE="+(deletion!=null)+", INSERT="+(insertion!=null));
            System.out.println("[exactIND] enabled DELETE="+useDelete+", INSERT="+useInsert+"; disabled inputs are ignored");
            Path state=Paths.get(required("STATE_DIRECTORY")),output=Paths.get(required("OUTPUT_DIRECTORY"));
            if(Files.exists(state)||Files.exists(output))throw new IllegalArgumentException("Use new state and output directories");
            Path spool=tempFile(temporary),schedule=tempFile(temporary);String relation=export(initial,spool,"INITIAL");
            try(CSVPrinter p=new CSVPrinter(Files.newBufferedWriter(schedule,StandardCharsets.UTF_8),CSVFormat.RFC4180)){
                p.printRecord("round","operation","file");
                if(useDelete){Path file=tempFile(temporary);export(deletion,file,"DELETE");p.printRecord("01","DELETE",file.toString());}
                if(useInsert){Path file=tempFile(temporary);export(insertion,file,"INSERT");p.printRecord("01","INSERT",file.toString());}
            }
            Main.run(spool,schedule,state,output,false,true,32,100000,relation);
            List<Main.Event> events=Main.schedule(schedule);String label="000_initial";
            if(!events.isEmpty()){Main.Event e=events.get(events.size()-1);label=String.format(Locale.ROOT,"%03d_%s_%s",events.size(),e.round,e.operation.toLowerCase(Locale.ROOT));}
            // Platform result receiver represents the final snapshot. Per-event snapshots are in OUTPUT_DIRECTORY.
            System.out.println("[exactIND] sending final results to Metanome: "+label);
            long sent=0;
            try(Input in=new Input(output.resolve(label+".csv"),false)){List<String> row;while((row=in.next())!=null){receiver.receiveResult(new InclusionDependency(new ColumnPermutation(new ColumnIdentifier(relation,row.get(0))),new ColumnPermutation(new ColumnIdentifier(relation,row.get(1)))));sent++;}}
            System.out.println("[exactIND] COMPLETE; results sent="+sent);
        } catch(Exception e){throw new AlgorithmExecutionException("Exact IND reproduction failed: "+e.getMessage(),e);}
        finally {for(Path file:temporary)try{Files.deleteIfExists(file);}catch(Exception ignored){}}
    }
    private String required(String key){String value=config.get(key);if(value==null||value.isEmpty())throw new IllegalArgumentException("Missing "+key);return value;}
    private static Path tempFile(List<Path> files) throws Exception {Path p=Files.createTempFile("exact-ind-input-",".csv");files.add(p);return p;}
    // All three inputs are parsed by Metanome. Export logical values as RFC CSV without re-escaping backslashes.
    private static String export(RelationalInputGenerator generator,Path file,String role) throws Exception {
        try(RelationalInput in=generator.generateNewCopy();CSVPrinter p=new CSVPrinter(Files.newBufferedWriter(file,StandardCharsets.UTF_8),CSVFormat.RFC4180)){
            System.out.println("[exactIND] exporting "+role+": "+in.relationName());long rows=0;
            p.printRecord(in.columnNames());while(in.hasNext()){p.printRecord(in.next());if(++rows%10000==0)System.out.println("[exactIND] exporting "+role+" rows="+rows);}
            System.out.println("[exactIND] exported "+role+" rows="+rows);return in.relationName();
        }
    }
}
