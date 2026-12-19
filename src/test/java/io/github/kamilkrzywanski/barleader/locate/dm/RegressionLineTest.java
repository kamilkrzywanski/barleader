/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Line;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A regression line keeps its points in a pool it reuses after a reset, a pop, a cut and the points an evaluation
 * leaves out. Kept and changed that way, through a few thousand steps, it holds the points and gives the fits a
 * line made afresh from the same points gives.
 */
class RegressionLineTest {
    @Test
    void aLineReusedHoldsAndFitsWhatAFreshLineDoes() {
        Random random = new Random(31);
        Line line = new Line();
        List<P> model = new ArrayList<>();
        P inward = new P(0, 1);
        boolean inwardKnown = true;
        double angle = 0.3;
        line.setInward(inward);
        for (int round = 0; round < 5000; round++) {
            int op = random.nextInt(12);
            if (op < 6) {
                P p = next(random, model.size(), angle);
                line.add(p);
                model.add(p.copy());
                // the line keeps the point, not the caller's object
                p.x = -1e9;
                p.y = -1e9;
            } else if (op == 6) {
                line.reverse();
                Collections.reverse(model);
            } else if (op == 7 && !model.isEmpty()) {
                line.pop();
                model.remove(model.size() - 1);
            } else if (op == 8 && inwardKnown && model.size() >= 3) {
                boolean update = random.nextBoolean();
                double max = 0.5 + 3 * random.nextDouble();
                Line fresh = fresh(model, inward);
                assertEquals(fresh.evaluate(max, update), line.evaluate(max, update), "round " + round);
                for (int i = 0; i < 4; i++) {
                    P probe = new P(100 * random.nextDouble(), 100 * random.nextDouble());
                    assertEquals(fresh.signedDistance(probe), line.signedDistance(probe), "round " + round);
                }
                if (update) {
                    model = points(fresh);
                }
            } else if (op == 9 && model.size() >= 16) {
                Line fresh = fresh(model, inward);
                assertEquals(fresh.truncateIfL(), line.truncateIfL(), "round " + round);
                model = points(fresh);
                inwardKnown = false;
            } else if (op == 10 && inwardKnown && model.size() >= 2) {
                Line fresh = fresh(model, inward);
                assertEquals(fresh.evaluate(), line.evaluate(), "round " + round);
                assertEquals(fresh.centroid().x, line.centroid().x);
                assertEquals(fresh.centroid().y, line.centroid().y);
                assertEquals(fresh.highRes(), line.highRes());
                assertEquals(fresh.length(), line.length());
            } else if (op == 11) {
                line.reset();
                model.clear();
                angle = 2 * Math.PI * random.nextDouble();
                inward = new P(-Math.sin(angle), Math.cos(angle));
                inwardKnown = true;
                line.setInward(inward);
            }
            assertEquals(model.size(), line.size(), "round " + round);
            for (int i = 0; i < model.size(); i++) {
                assertEquals(model.get(i).x, line.point(i).x, "round " + round + " point " + i);
                assertEquals(model.get(i).y, line.point(i).y, "round " + round + " point " + i);
            }
        }
    }

    /** A pixel center near the line at {@code angle}, now and then off it, as a trace gives. */
    private static P next(Random random, int index, double angle) {
        double off = random.nextInt(10) == 0 ? 6 * random.nextGaussian() : 0.6 * random.nextGaussian();
        double x = 20 + index * Math.cos(angle) - off * Math.sin(angle);
        double y = 20 + index * Math.sin(angle) + off * Math.cos(angle);
        return new P(Math.floor(x) + 0.5, Math.floor(y) + 0.5);
    }

    private static Line fresh(List<P> points, P inward) {
        Line line = new Line();
        line.setInward(inward);
        for (P p : points) {
            line.add(p);
        }
        return line;
    }

    private static List<P> points(Line line) {
        List<P> points = new ArrayList<>();
        for (int i = 0; i < line.size(); i++) {
            points.add(line.point(i).copy());
        }
        return points;
    }
}
