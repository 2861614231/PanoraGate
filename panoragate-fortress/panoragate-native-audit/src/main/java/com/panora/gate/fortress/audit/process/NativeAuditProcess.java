package com.panora.gate.fortress.audit.process;

import com.alibaba.fastjson2.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;

/** Encoding and full MP4 decoding run in an owned JVM, outside the application process. */
public final class NativeAuditProcess implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(NativeAuditProcess.class.getName());
    private final Class<?> workerMain;
    NativeAuditProcess() { this(NativeAuditWorker.class); }
    public NativeAuditProcess(Class<?> workerMain) { this.workerMain = Objects.requireNonNull(workerMain); }
    private volatile Process process;
    private volatile boolean cancelled;
    private static final Map<String,Long> READY = new HashMap<>();
    static synchronized void load(String protocol) throws IOException {
        long now=System.nanoTime();
        Long checked=READY.get(protocol);if(checked!=null && now-checked<TimeUnit.MINUTES.toNanos(5))return;
        try(var worker=new NativeAuditProcess()) {
            JSONObject command=new JSONObject();command.put("action","check");command.put("protocol",protocol);
            worker.execute(command,()->{},30);
            READY.put(protocol,System.nanoTime());
        }
    }
    public JSONObject execute(JSONObject command,Runnable quota,long seconds) throws IOException {
        // The child extracts native libraries into its own directory. Clean up after exit,
        // including on Windows where loaded DLLs cannot be deleted by the worker itself.
        Path scratch = Files.createTempDirectory("panoragate-audit-worker-").toAbsolutePath();
        Process owned=null;
        try {
            Path result = Files.createFile(scratch.resolve("result.json")), args = scratch.resolve("worker.args");
            var arguments = javaCommand(workerMain, scratch); var lines = new ArrayList<String>();
            for(String arg:arguments.subList(1,arguments.size()))lines.add("\""+arg.replace("\\","\\\\").replace("\"","\\\"")+"\"");
            Files.write(args,lines,StandardCharsets.UTF_8);
            var builder=new ProcessBuilder(arguments.getFirst(),"@"+args);
            var inherited=new HashMap<>(builder.environment());builder.environment().clear();
            for(String key:List.of("SystemRoot","WINDIR","PATH","TEMP","TMP","HOME","USERPROFILE","LANG","LC_ALL"))
                if(inherited.containsKey(key))builder.environment().put(key,inherited.get(key));
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            quota.run();if(cancelled)throw new IOException("Audit encoding cancelled");
            owned=builder.start();process=owned;
            if(cancelled)terminate(owned);
            command.put("result",result.toString());
            try(var input=new DataOutputStream(owned.getOutputStream())){input.writeUTF(command.toJSONString());}
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
            while(!owned.waitFor(200,TimeUnit.MILLISECONDS)) {
                quota.run();
                if(cancelled||System.nanoTime()>deadline)throw new IOException("Audit process cancelled or timed out");
            }
            quota.run();
            if(!Files.isRegularFile(result,LinkOption.NOFOLLOW_LINKS)||Files.size(result)>16384)throw new IOException("Invalid native audit response");
            JSONObject response=JSONObject.parseObject(Files.readString(result));
            if(owned.exitValue()!=0||response==null||!response.getBooleanValue("ok"))
                throw new IOException("Native audit worker failed"+(response==null?"":": "+response.getString("error")));
            return response;
        } catch(InterruptedException error){Thread.currentThread().interrupt();throw new IOException("Audit process interrupted",error);}
        catch(RuntimeException error){throw new IOException("Audit storage or worker unavailable",error);}
        finally {
            boolean interrupted = Thread.interrupted();
            try {
                if (owned != null && owned.isAlive()) {
                    terminate(owned);
                    try { if (!owned.waitFor(10, TimeUnit.SECONDS)) throw new IOException("Audit worker failed to exit"); }
                    catch (InterruptedException error) { interrupted = true; }
                }
                if (owned == null || !owned.isAlive()) cleanup(scratch);
            } finally {
                process = null;
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }
    private static void cleanup(Path scratch) {
        for (int attempt = 0; ; attempt++) {
            try {
                Files.walkFileTree(scratch, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        Files.deleteIfExists(file);
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                        if (error != null) throw error;
                        Files.deleteIfExists(dir);
                        return FileVisitResult.CONTINUE;
                    }
                });
                return;
            } catch (IOException error) {
                if (error instanceof AccessDeniedException && attempt < 10) {
                    // Windows may still be releasing mapped DLLs, or scanning them after exit.
                    try { Thread.sleep(50); continue; }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                }
                LOG.log(System.Logger.Level.WARNING, "Could not remove native audit worker scratch directory: " + scratch, error);
                return;
            }
        }
    }
    static List<String> javaCommand() { return javaCommand(NativeAuditWorker.class, null); }
    private static List<String> javaCommand(Class<?> workerMain, Path scratch) {
        var command=new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"),"bin",System.getProperty("os.name","").startsWith("Windows")?"java.exe":"java").toString());
        command.add("-Xmx256m");
        for(String key:List.of("java.io.tmpdir","org.bytedeco.javacpp.cachedir","fortress.audit.native-library")) {
            String value = scratch != null && key.equals("java.io.tmpdir") ? scratch.toString() : System.getProperty(key);
            if (value != null) command.add("-D" + key + "=" + value);
        }
        boolean boot=NativeAuditProcess.class.getClassLoader().getClass().getName().contains("Launched");
        if(boot){command.add("-Dloader.main="+workerMain.getName());
            for(String key:List.of("loader.path","loader.home")){String value=System.getProperty(key);if(value!=null)command.add("-D"+key+"="+value);}}
        command.add("-cp");command.add(System.getProperty("java.class.path"));
        command.add(boot?"org.springframework.boot.loader.launch.PropertiesLauncher":workerMain.getName());return command;
    }
    private static void terminate(Process child) {
        child.descendants().forEach(ProcessHandle::destroyForcibly);
        child.destroyForcibly();
    }
    public void cancel(){cancelled=true;Process owned=process;if(owned!=null)terminate(owned); }
    @Override public void close(){cancel();}
}
