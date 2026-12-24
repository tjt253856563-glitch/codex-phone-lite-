package app.codexphonelite;

import android.app.Service;
import android.content.*;
import android.os.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** One isolated UID per execution. Only code and an input string cross into it. */
public final class PythonService extends Service {
    private static native byte[] compute(byte[] source, byte[] input);
    private Messenger endpoint;
    private boolean started;

    @Override public IBinder onBind(Intent intent) {
        if (!android.os.Process.isIsolated()) return null;
        endpoint=new Messenger(new Handler(Looper.getMainLooper(), msg -> {
            if(started)return true;
            started=true;
            Bundle args=msg.getData();
            Messenger recipient=msg.replyTo;
            new Handler(Looper.getMainLooper()).postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()),4500);
            new Thread(() -> {
                Message response=Message.obtain();
                try{
                    System.loadLibrary("litepy");
                    byte[] value=compute(args.getByteArray("source"),args.getByteArray("input"));
                    response.getData().putByteArray("answer",value);
                }catch(LinkageError | RuntimeException e){response.getData().putString("error","PYTHON_UNAVAILABLE");}
                try{recipient.send(response);}catch(RemoteException ignored){}
            },"python-compute").start();
            return true;
        }));
        return endpoint.getBinder();
    }

    static byte[] run(Context host,String code,String input,BooleanSupplier live) throws Exception {
        CompletableFuture<Bundle> answer=new CompletableFuture<>();
        Messenger inbox=new Messenger(new Handler(Looper.getMainLooper(),msg->{
            answer.complete(msg.getData());
            return true;
        }));
        var service=new ServiceConnection(){
            public void onServiceConnected(ComponentName name, IBinder binder){
                if(!live.getAsBoolean() || answer.isDone()){answer.complete(null);return;}
                Message request=Message.obtain();
                request.replyTo=inbox;
                request.getData().putByteArray("source",code.getBytes(StandardCharsets.UTF_8));
                request.getData().putByteArray("input",input.getBytes(StandardCharsets.UTF_8));
                try{new Messenger(binder).send(request);}catch(RemoteException e){answer.complete(null);}
            }
            public void onServiceDisconnected(ComponentName name){answer.complete(null);}
            public void onBindingDied(ComponentName name){answer.complete(null);}
            public void onNullBinding(ComponentName name){answer.complete(null);}
        };
        if(!host.bindIsolatedService(new Intent(host,PythonService.class),BIND_AUTO_CREATE,
                "job"+J.token().substring(0,16),host.getMainExecutor(),service))throw new IOException("PYTHON_UNAVAILABLE");
        try{
            Bundle data=answer.get(7,TimeUnit.SECONDS);
            if(data==null)throw new IOException("PYTHON_STOPPED");
            byte[] result=data.getByteArray("answer");
            if(result==null || result.length==0 || result.length>65537)throw new IOException("PYTHON_UNAVAILABLE");
            return result;
        }catch(TimeoutException e){throw new IOException("PYTHON_STOPPED");}
        finally{answer.cancel(false);host.unbindService(service);}
    }
}
