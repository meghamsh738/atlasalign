package org.atlasalign.plugin.analysis;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.atlasalign.application.analysis.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class RegionalSeriesTest {
 @TempDir Path tmp;
 private RegionalSeries.Section section(String animal, String id, Long count, Double area) {
  var src=new AnalysisFixtures.Source();var j=AnalysisFixtures.job(src,"job-"+id,AnalysisSelection.Mode.PLANE_2D);
  var job=new AnalysisJob(j.schema(),j.jobId(),animal,id,j.sourceTitle(),j.source(),j.sourceContext(),j.alignmentRevision(),j.roiRevision(),j.alignmentAccepted(),j.selection(),j.regions(),false,List.of(),"","");
  return new RegionalSeries.Section(job,List.of(new RegionalMeasurements.Result("dg","DG example","BILATERAL",100,count,area,null,count!=null&&area!=null?count/area:null,null,List.of(),"reviewed fixture")),"fixture");
 }
 @Test void poolsCountsAndDenominatorsNotDensitiesAndSeparatesAnimals() {
  var result=RegionalSeries.summarize(List.of(section("a","1",2L,1.),section("a","2",18L,3.),section("b","1",3L,1.)));
  assertEquals(2,result.size());assertEquals(20L,result.get(0).objects());assertEquals(4.,result.get(0).areaMm2());assertEquals(5.,result.get(0).density());
  assertEquals(3L,result.get(1).objects());
  assertThrows(IllegalArgumentException.class,()->RegionalSeries.summarize(List.of(section("a","1",2L,1.),section("a","1",3L,1.))));
 }
 @Test void unavailableCountsAndCalibrationStayUnavailable() throws Exception {
  var result=RegionalSeries.summarize(List.of(section("a","1",null,1.),section("a","2",2L,null)));
  assertNull(result.get(0).objects());assertNull(result.get(0).areaMm2());assertNull(result.get(0).density());
  RegionalSeries.writeCsv(tmp.resolve("series.csv"),result); assertTrue(Files.readString(tmp.resolve("series.csv")).contains("not used to extrapolate"));
 }
 @Test void realSavedResultChecksExactRegionIdentityAndArtifacts()throws Exception {
  var source=new AnalysisFixtures.Source();var j=AnalysisFixtures.job(source,"series-load",AnalysisSelection.Mode.PLANE_2D);
  var run=new AnalysisService(source).run(j,tmp,()->false,(s,p)->{});
  var saved=RegionalSeries.load(run.directory());assertEquals(j,saved.job());
  var path=run.directory().resolve("manifest.json");var data=AnalysisFiles.JSON.readTree(path.toFile());
  var original = data.deepCopy();
  ((com.fasterxml.jackson.databind.node.ObjectNode)data.path("regions").get(0)).put("objectCount",9999);
  AnalysisFiles.JSON.writeValue(path.toFile(),data);
  assertThrows(java.io.IOException.class,()->RegionalSeries.load(run.directory()));
  data = original.deepCopy();
  ((com.fasterxml.jackson.databind.node.ObjectNode)data.path("regions").get(0)).put("areaMm2",9999.0);
  AnalysisFiles.JSON.writeValue(path.toFile(),data);
  assertThrows(java.io.IOException.class,()->RegionalSeries.load(run.directory()));
  data = original.deepCopy();
  ((com.fasterxml.jackson.databind.node.ObjectNode)data.path("regions").get(0)).put("regionName","different");
  AnalysisFiles.JSON.writeValue(path.toFile(),data);
  assertThrows(java.io.IOException.class,()->RegionalSeries.load(run.directory()));
  ((com.fasterxml.jackson.databind.node.ObjectNode)original).remove("artifacts");
  AnalysisFiles.JSON.writeValue(path.toFile(),original);
  assertThrows(java.io.IOException.class,()->RegionalSeries.load(run.directory()));
 }
}
