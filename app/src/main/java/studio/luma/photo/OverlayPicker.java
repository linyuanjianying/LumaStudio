package studio.luma.photo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/** A short-lived, non-exported bridge to the system picker; no media-library permission. */
public final class OverlayPicker extends Activity {
    private static final int PHOTO = 47;
    private RuntimeSession session;
    private McpServer owner;
    private int revision;
    private boolean restoreOnClose = true;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = RuntimeSession.get(this);
        owner = session.server;
        revision = state == null ? session.ed.version : state.getInt("revision");
        // A stale result after process death or after stopping MCP must never replace a canvas.
        if (owner == null || (state != null && !owner.runId.equals(state.getString("run")))) {
            message("请先在映简开启 MCP"); close(); return;
        }
        session.preview.pickerOpened();
        if (state == null) {
            if (session.busy.get()) { message("正在处理图片，请稍候再选图"); close(); return; }
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
            try { startActivityForResult(pick, PHOTO); }
            catch (RuntimeException unavailable) { message("无法打开系统选图，请在映简内导入"); close(); }
        } else if (state.getParcelable("selected") instanceof Uri uri) {
            selected = uri; confirmOrLoad(uri);
        }
    }

    private Uri selected;
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("revision", revision);
        if (owner != null) out.putString("run", owner.runId);
        if (selected != null) out.putParcelable("selected",selected);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request != PHOTO) return;
        if (result != RESULT_OK || data == null || data.getData() == null) { close(); return; }
        selected = data.getData();
        if (!"content".equals(selected.getScheme())) { message("无法读取所选图片，请重新选择"); close(); return; }
        confirmOrLoad(selected);
    }

    private boolean unchanged() { return owner == session.server && revision == session.ed.version; }
    private void confirmOrLoad(Uri uri) {
        if (!unchanged()) { message("画布已变化，请重新选图"); close(); return; }
        if (!session.ed.hasEdits()) { load(uri); return; }
        new AlertDialog.Builder(this, R.style.LumaDialog).setTitle("替换当前画布？")
                .setMessage("新图片将替换当前画布并清除撤销记录。原图和已保存的图片不受影响。")
                .setNegativeButton("保留当前画布", (d,w)->close())
                .setPositiveButton("替换画布", (d,w)->load(uri))
                .setOnCancelListener(d->close()).show();
    }

    private void load(Uri uri) {
        if (!unchanged() || !session.begin("local","正在读取所选图片…")) {
            message("画布正忙或已变化，请重新选图"); close(); return;
        }
        restoreOnClose = false;
        session.preview.pickerLoading(owner);
        // Keep this Activity (and its temporary URI grant) until the read completes.
        session.worker.execute(()->{
            boolean ok = false;
            Bitmap image = null;
            if (unchanged()) try {
                image = Editor.decode(ImageDecoder.createSource(getContentResolver(),uri));
                synchronized (session) {
                    if (unchanged()) { session.ed.open(image); ok = true; }
                }
            } catch (Exception | OutOfMemoryError ignored) { }
            if (!ok && image != null) image.recycle();
            boolean loaded = ok;
            session.done();
            session.main.post(()->{
                session.preview.pickerFinished(owner,loaded);
                message(loaded ? "图片已就绪，回到 Agent 下指令即可修图" : "未能导入图片，请重新选择");
                close();
            });
        });
    }
    private void message(String text) { Toast.makeText(getApplicationContext(),text,Toast.LENGTH_SHORT).show(); }
    private void close() { if (restoreOnClose && owner != null) session.preview.pickerCancelled(owner); finishAndRemoveTask(); }
    @Override public void onBackPressed() { if (restoreOnClose) close(); }
}
