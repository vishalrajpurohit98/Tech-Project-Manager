package com.vishalrajpurohit.studyhub;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        // Study Hub's own native features: widget, reading aloud in the background, sharing into the app.
        registerPlugin(StudyNativePlugin.class);
        super.onCreate(savedInstanceState);
    }
}
