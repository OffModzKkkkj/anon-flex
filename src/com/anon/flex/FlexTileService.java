// [MAHI68] FlexTileService — quick settings tile "ANON Flex": alterna o overlay no app em foco sem usar botao de volume.
package com.anon.flex;

import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class FlexTileService extends TileService {
    private static final String ACTION_TOGGLE = "net.anon.flex.toggle";

    @Override
    public void onStartListening() {
        super.onStartListening();
        try {
            Tile t = getQsTile();
            if (t != null) {
                t.setLabel("ANON Flex");
                t.setState(Tile.STATE_INACTIVE);
                t.updateTile();
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onClick() {
        super.onClick();
        try {
            Intent i = new Intent(ACTION_TOGGLE);
            if (Build.VERSION.SDK_INT >= 26) {
                sendBroadcast(i);
            } else {
                sendBroadcast(i);
            }
            Tile t = getQsTile();
            if (t != null) {
                t.setState(Tile.STATE_ACTIVE);
                t.updateTile();
            }
        } catch (Throwable ignored) {}
    }
}
