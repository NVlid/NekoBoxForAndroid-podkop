package io.nekohasekai.sagernet.aidl;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback;

interface ISagerNetService {
  int getState();
  String getProfileName();

  void registerCallback(in ISagerNetServiceCallback cb, int id);
  oneway void unregisterCallback(in ISagerNetServiceCallback cb);

  int urlTest();
  ParcelFileDescriptor downloadSubscription(String link, String userAgent, out Bundle headers);
  String matchRoute(String host, int port, String network, String protocol, String packageName);
}
