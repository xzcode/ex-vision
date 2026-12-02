package io.exvision.ai;

import java.util.List;

/** Dwell measures continuous sampled occupancy of a region, not identity tracking of one person. */
final class AiRuleEvaluator {
    record Observation(String revision,long firstSeen,long lastSeen){}
    record Evaluation(Observation observation,List<Detection> matches,boolean satisfied){}
    static Evaluation evaluate(AiService.Rule rule,String cameraRevision,List<Detection> detections,Observation previous,long now){
        List<Detection> matches=detections.stream().filter(d->d.label().equals(rule.label())&&d.confidence()>=rule.confidence())
            .filter(d->inside((d.x1()+d.x2())/2,(d.y1()+d.y2())/2,rule)).toList();
        if(matches.size()<rule.minimumObjects())return new Evaluation(null,matches,false);
        String revision=rule.updatedAt()+":"+cameraRevision;
        if(previous==null||!previous.revision.equals(revision)||now<previous.lastSeen||now-previous.lastSeen>Math.max(5000,rule.sampleSeconds()*2500L))
            previous=new Observation(revision,now,now);
        Observation next=new Observation(revision,previous.firstSeen,now);
        return new Evaluation(next,matches,now-next.firstSeen>=rule.dwellSeconds()*1000L);
    }
    static boolean inside(double x,double y,AiService.Rule rule){return x>=rule.x1()&&x<=rule.x2()&&y>=rule.y1()&&y<=rule.y2();}
}
