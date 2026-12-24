package test.shevery;

import android.app.Application;

import com.hamondev.shevery.api.SheveryApiConstants;
import com.hamondev.shevery.api.SheveryPrivilege;
import com.hamondev.shevery.api.SheveryProvider;
import com.hamondev.shevery.api.flow.SheveryFlow;

import kotlinx.coroutines.flow.Flow;
import moe.shizuku.server.IShizukuService;

public final class Consumer extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        if (!SheveryApiConstants.PERMISSION_PRIVILEGED_API.equals(SheveryProvider.PERMISSION)) {
            throw new IllegalStateException("Permission namespace mismatch");
        }
        Flow<SheveryPrivilege.Snapshot> events = SheveryFlow.connectionEvents();
        if (events == null) throw new IllegalStateException("Missing connection flow");
        IShizukuService service = IShizukuService.Stub.asInterface(SheveryPrivilege.getBinder());
        if (service != null) {
            android.util.Log.d("Consumer", "Received Shevery service");
        }
    }
}
