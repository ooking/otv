package com.xiaomitv.dtmb;

interface IMihomo {
    byte[] nodes(in byte[] profile);
    byte[] open(in byte[] profile, String node, boolean probe);
}
