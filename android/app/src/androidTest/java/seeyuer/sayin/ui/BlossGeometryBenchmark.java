package seeyuer.sayin.ui;

import android.os.Debug;
import android.util.Log;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntToDoubleFunction;
import seeyuer.miuix.foundation.shape.BlossSegment;
import seeyuer.miuix.foundation.shape.BlossShoulderKt;

final class BlossGeometryBenchmark {
    private BlossGeometryBenchmark() {}

    static void report() {
        int size = 64;
        double maximum = Math.toRadians(30);
        double[] limits = new double[size];
        double[] angles = new double[size];
        List<List<BlossSegment>> shoulders = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            limits[i] = 1 + 0.75 * (0.12 + i / 140.0);
            angles[i] = BlossShoulderKt.resolveBlossAngle(maximum, limits[i]);
            shoulders.add(BlossShoulderKt.integrateBlossShoulder(angles[i]));
        }
        measure("resolve", i -> BlossShoulderKt.resolveBlossAngle(maximum, limits[i]));
        measure("integrate", i -> BlossShoulderKt.integrateBlossShoulder(angles[i]).get(0).getCrossStart());
        measure("fit-outer", i -> BlossShoulderKt.fitBlossShoulder(angles[i], 0, shoulders.get(i)).get(1).getStartHandle());
        measure("fit-inner", i -> BlossShoulderKt.fitBlossShoulder(angles[i], 0.16, shoulders.get(i)).get(1).getStartHandle());
    }

    private static void measure(String name, IntToDoubleFunction operation) {
        batch(operation);
        double[] samples = new double[7];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = batch(operation);
        }
        Arrays.sort(samples);
        Log.i("SquircleComparison", "geometry " + name + " CPU us/call median=" + samples[3]
            + " range=" + samples[0] + ".." + samples[6]);
    }

    private static double batch(IntToDoubleFunction operation) {
        int count = 1024;
        double sum = 0;
        long start = Debug.threadCpuTimeNanos();
        for (int i = 0; i < count; i++) {
            sum += operation.applyAsDouble(i % 64);
        }
        long elapsed = Debug.threadCpuTimeNanos() - start;
        if (!(sum > 0) || elapsed <= 0) {
            throw new AssertionError("Geometry benchmark did not produce a valid result");
        }
        return elapsed / (count * 1000.0);
    }
}
