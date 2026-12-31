package io.github.lswlc33.zeehowebnext;

import java.io.File;
import java.io.IOException;

public final class Ae3MeterPackageRegression {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("expected valid and invalid DASH.zip paths");
        String version = Ae3MeterPackage.verify(new File(args[0]));
        if (!version.equals("SW.1.03.91")) throw new AssertionError("Unexpected package version: " + version);
        try {
            Ae3MeterPackage.verify(new File(args[1]));
            throw new AssertionError("Incomplete package was accepted");
        } catch (IOException expected) {
            System.out.println("AE3 T507 package: valid sample accepted, incomplete package rejected");
        }
    }
}
