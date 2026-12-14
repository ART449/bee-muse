package com.iartlabs.beemuse;

import android.accessibilityservice.*;
import android.app.KeyguardManager;
import android.graphics.*;
import android.os.*;
import android.view.WindowManager;
import android.view.accessibility.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class BeeAccessibilityService extends AccessibilityService {
  static BeeAccessibilityService active;
  private String previousPackage="";
  private boolean busy;
  private final Handler main = new Handler(Looper.getMainLooper());
  private FloatingControls floating;

  @Override protected void onServiceConnected() {
    super.onServiceConnected();
    active = this;
    if (floating != null) floating.close();
    floating = new FloatingControls(this);
  }
  @Override public void onAccessibilityEvent(AccessibilityEvent event){
    if(event.getEventType()==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.getPackageName()!=null){String p=event.getPackageName().toString();if(p.contains("permissioncontroller"))BeeNotificationService.permissionNotice();if(!p.equals(getPackageName())&&!p.startsWith("com.google.android.googlequicksearchbox"))previousPackage=p;}
    if (floating != null) floating.windowsChanged();
  }
  @Override public void onInterrupt() {
    if (floating != null) floating.interrupt();
  }
  @Override public boolean onUnbind(android.content.Intent intent) {
    detachControls();
    return super.onUnbind(intent);
  }
  @Override public void onDestroy() {
    detachControls();
    super.onDestroy();
  }
  private void detachControls() {
    if (floating != null) floating.close();
    floating = null;
    if (active == this) active = null;
  }
  String target(){return previousPackage;}
  private void reply(DeviceActions action,String result,Consumer<String> callback){busy=false;ActionJournal.record(this,action.type,result);callback.accept(result);}
  private boolean sensitive(AccessibilityNodeInfo root){
    ArrayDeque<AccessibilityNodeInfo> nodes=new ArrayDeque<>();nodes.add(root);int budget=2000;
    while(!nodes.isEmpty()&&budget-->0){AccessibilityNodeInfo n=nodes.removeFirst();if(n.isPassword())return true;for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo child=n.getChild(i);if(child!=null)nodes.addLast(child);}}
    return !nodes.isEmpty();
  }
  private boolean protectedPackage(String p){return p.equals("com.android.settings")||p.equals("com.android.systemui")||p.contains("permissioncontroller")||p.contains("packageinstaller");}
  static final class Target {
    final String pkg;
    final int windowId;
    Target(String pkg, int windowId) {
      this.pkg = pkg;
      this.windowId = windowId;
    }
    boolean matches(AccessibilityNodeInfo root) {
      return root != null && pkg.contentEquals(String.valueOf(root.getPackageName()))
              && (windowId == -1 || windowId == root.getWindowId());
    }
  }

  // The keyboard and our panel can have focus while the recipient is still underneath.
  // getWindows() is in descending layer order. An active system window vetoes the target.
  AccessibilityNodeInfo applicationUnderControls() {
    if (getSystemService(KeyguardManager.class).isDeviceLocked()) return null;
    AccessibilityWindowInfo first = null;
    for (AccessibilityWindowInfo window : getWindows()) {
      int type = window.getType();
      if (type == AccessibilityWindowInfo.TYPE_SYSTEM && (window.isActive() || window.isFocused())) return null;
      if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
      if (first == null) first = window;
      if (window.isFocused() || window.isActive()) {
        first = window;
        break;
      }
    }
    AccessibilityNodeInfo root = first == null ? null : first.getRoot();
    String pkg = root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
    return pkg.isEmpty() || pkg.equals(getPackageName()) || protectedPackage(pkg) ? null : root;
  }

  Target pinApplication() {
    AccessibilityNodeInfo root = applicationUnderControls();
    if (root == null || root.getPackageName() == null || sensitive(root)) return null;
    return new Target(root.getPackageName().toString(), root.getWindowId());
  }

  void execute(DeviceActions action,String expected,Consumer<String> callback){
    execute(action, new Target(expected, -1), () -> active == this, callback);
  }
  void execute(DeviceActions action, Target target, BooleanSupplier current, Consumer<String> callback) {
    if(busy){callback.accept("Otra acción sigue en curso.");return;}
    busy=true;
    KeyguardManager lock=getSystemService(KeyguardManager.class);
    AccessibilityNodeInfo root=getRootInActiveWindow();String actual=root==null||root.getPackageName()==null?"":root.getPackageName().toString();
    if(!current.getAsBoolean()||lock.isDeviceLocked()||actual.isEmpty()||actual.equals(getPackageName())||!target.matches(root)||protectedPackage(actual)||sensitive(root)){
      reply(action,"No se ejecutó: cambió la aplicación, el teléfono está bloqueado o la pantalla requiere interacción directa.",callback);return;
    }
    if(action.type.equals("back")||action.type.equals("home")){boolean accepted=performGlobalAction(action.type.equals("back")?GLOBAL_ACTION_BACK:GLOBAL_ACTION_HOME);reply(action,accepted?"Android aceptó la navegación; comprueba la pantalla.":"Android rechazó la navegación.",callback);return;}
    Rect bounds=new Rect();root.getBoundsInScreen(bounds);
    if(action.type.equals("label")){
      List<AccessibilityNodeInfo> matches=root.findAccessibilityNodeInfosByText(action.argument),exact=new ArrayList<>();
      for(AccessibilityNodeInfo n:matches){String t=n.getText()==null?"":DeviceActions.normalize(n.getText().toString()),d=n.getContentDescription()==null?"":DeviceActions.normalize(n.getContentDescription().toString());if((t.equals(action.argument)||d.equals(action.argument))&&n.isVisibleToUser()&&n.isEnabled())exact.add(n);}
      if(exact.size()!=1){reply(action,"No se ejecutó: el texto no identifica un único elemento visible.",callback);return;}
      exact.get(0).getBoundsInScreen(bounds);
    }
    android.util.DisplayMetrics dm=new android.util.DisplayMetrics();getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(dm);
    float x=bounds.exactCenterX(),y=bounds.exactCenterY(),endX=x,endY=y;long duration=90;
    if(action.type.equals("tap")||action.type.equals("hold")||action.type.equals("drag")){x=action.points[0];y=action.points[1];endX=x;endY=y;if(action.type.equals("hold"))duration=900;if(action.type.equals("drag")){endX=action.points[2];endY=action.points[3];duration=700;}}
    if(action.type.equals("down")||action.type.equals("up")){float delta=Math.min(dm.heightPixels*.20f,bounds.height()*.25f);y=bounds.exactCenterY()+(action.type.equals("down")?delta/2:-delta/2);endY=y+(action.type.equals("down")?-delta:delta);duration=350;}
    if(x<0||y<0||endX<0||endY<0||x>=dm.widthPixels||endX>=dm.widthPixels||y>=dm.heightPixels||endY>=dm.heightPixels){reply(action,"Coordenadas fuera de la pantalla del teléfono.",callback);return;}
    Path path=new Path();path.moveTo(x,y);if(x!=endX||y!=endY)path.lineTo(endX,endY);
    CalculatorReadout readout = target.windowId == -1 ? null : CalculatorReadout.before(root, action);
    GestureDescription gesture=new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path,0,duration)).build();
    boolean sent=dispatchGesture(gesture,new GestureResultCallback(){
      @Override public void onCompleted(GestureDescription g) {
        if (readout == null) {
          reply(action, "Android completó el gesto; comprueba el resultado en la aplicación.", callback);
        } else {
          verifyDisplay(action, target, current, readout, SystemClock.uptimeMillis() + 1600, callback);
        }
      }
      @Override public void onCancelled(GestureDescription g){reply(action,"Android canceló el gesto.",callback);}
    },new Handler(Looper.getMainLooper()));
    if(!sent)reply(action,"Android no aceptó el gesto.",callback);
  }

  private void verifyDisplay(DeviceActions action, Target target, BooleanSupplier current,
                             CalculatorReadout readout, long deadline, Consumer<String> callback) {
    if (active == this && current.getAsBoolean() && !getSystemService(KeyguardManager.class).isDeviceLocked()) {
      AccessibilityNodeInfo root = getRootInActiveWindow();
      if (target.matches(root) && !sensitive(root)) {
        if (readout.confirmed(root)) {
          reply(action, "Visor verificado: 0 → " + readout.digit + " (" + readout.viewId + ")", callback);
          return;
        }
        if (SystemClock.uptimeMillis() < deadline) {
          main.postDelayed(() -> verifyDisplay(action, target, current, readout, deadline, callback), 80);
          return;
        }
      }
    }
    reply(action, "Android completó el gesto; cambio del visor sin verificar.", callback);
  }
}
