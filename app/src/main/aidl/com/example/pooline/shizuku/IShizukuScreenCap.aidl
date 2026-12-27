package com.example.pooline.shizuku;

import android.os.Bundle;

interface IShizukuScreenCap {
    Bundle captureOnce(int maxEdge);
    void destroy();
}
