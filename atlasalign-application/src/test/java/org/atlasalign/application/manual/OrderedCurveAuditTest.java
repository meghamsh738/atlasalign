package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class OrderedCurveAuditTest {
    @Test void nonuniformLineAndRepeatedVerticesHaveCompleteWitness() {
        verify(List.of(p(0,0),p(1,0),p(1,0),p(10,0)),
                List.of(p(0,0),p(8,0),p(10,0)), .001);
    }
    @Test void roundedCornerFitsWithoutFixedArclengthPairing() {
        verify(List.of(p(0,0),p(.6,0),p(1,.4),p(1,1)),
                List.of(p(0,0),p(1,0),p(1,1)), .3);
        assertTrue(OrderedCurveAudit.match(List.of(p(0,0),p(1,1)),
                List.of(p(0,0),p(1,0),p(1,1)), .5).isEmpty());
    }
    @Test void missedDetourAndReversedTraversalAreRejected() {
        assertTrue(OrderedCurveAudit.match(List.of(p(0,0),p(10,0)),
                List.of(p(0,0),p(5,5),p(10,0)), .5).isEmpty());
        assertTrue(OrderedCurveAudit.match(List.of(p(0,0),p(10,0),p(0,0),p(10,0)),
                List.of(p(0,0),p(10,0)), .5).isEmpty());
        assertTrue(OrderedCurveAudit.match(List.of(p(0,0),p(10,0)),
                List.of(p(1,0),p(10,0)), .5).isEmpty());
    }
    @Test void zeroLengthCurvesAreHandled() {
        verify(List.of(p(0,0),p(0,0)), List.of(p(0,0),p(.1,0),p(0,0)), .2);
    }
    private static void verify(List<Point2D> a, List<Point2D> b, double tolerance) {
        final var witness = OrderedCurveAudit.match(a,b,tolerance).orElseThrow();
        assertEquals(0, parameter(witness.get(0).first()));
        assertEquals(0, parameter(witness.get(0).second()));
        assertEquals(a.size()-1, parameter(witness.get(witness.size()-1).first()));
        assertEquals(b.size()-1, parameter(witness.get(witness.size()-1).second()));
        for (int k=1;k<witness.size();k++) {
            var old=witness.get(k-1); var next=witness.get(k);
            double ax=parameter(old.first()), bx=parameter(next.first());
            double ay=parameter(old.second()), by=parameter(next.second());
            assertTrue(bx>=ax && by>=ay);
            assertTrue(Math.ceil(bx-1e-12)-Math.floor(ax+1e-12)<=1);
            assertTrue(Math.ceil(by-1e-12)-Math.floor(ay+1e-12)<=1);
            for(int step=0;step<=20;step++) {
                double f=step/20.0;
                Point2D p=at(a,ax+f*(bx-ax)), q=at(b,ay+f*(by-ay));
                assertTrue(Math.hypot(p.x()-q.x(),p.y()-q.y())<=tolerance+1e-10);
            }
        }
    }
    private static double parameter(OrderedCurveAudit.CurvePosition p) {return p.segment()+p.fraction();}
    private static Point2D at(List<Point2D> curve,double t) {
        int i=Math.min(curve.size()-2,(int)Math.floor(t)); double f=t-i;
        Point2D a=curve.get(i),b=curve.get(i+1); return p(a.x()+f*(b.x()-a.x()),a.y()+f*(b.y()-a.y()));
    }
    private static Point2D p(double x,double y){return new Point2D(x,y);}
}
