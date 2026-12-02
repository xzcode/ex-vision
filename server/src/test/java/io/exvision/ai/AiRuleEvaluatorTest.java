package io.exvision.ai;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AiRuleEvaluatorTest {
    static AiService.Rule rule(){return new AiService.Rule("rule","camera","Gate occupancy",true,"person",.7,.25,.25,.75,.75,1,4,30,2,null,Instant.parse("2026-12-01T00:00:00Z"));}
    @Test void requiresClassConfidenceRegionAndContinuousOccupancyWithGapAndRevisionResets(){
        var rule=rule();var good=new Detection("person",.9,.3,.3,.5,.5);
        var first=AiRuleEvaluator.evaluate(rule,"r1",List.of(good),null,0);assertThat(first.satisfied()).isFalse();
        var second=AiRuleEvaluator.evaluate(rule,"r1",List.of(good),first.observation(),2000);assertThat(second.satisfied()).isFalse();
        var dwell=AiRuleEvaluator.evaluate(rule,"r1",List.of(good),second.observation(),4000);assertThat(dwell.satisfied()).isTrue();
        assertThat(AiRuleEvaluator.evaluate(rule,"r1",List.of(good),dwell.observation(),10000).satisfied()).isFalse();
        assertThat(AiRuleEvaluator.evaluate(rule,"r2",List.of(good),dwell.observation(),6000).satisfied()).isFalse();
        assertThat(AiRuleEvaluator.evaluate(rule,"r1",List.of(),dwell.observation(),6000).observation()).isNull();
        assertThat(AiRuleEvaluator.evaluate(rule,"r1",List.of(new Detection("car",.9,.3,.3,.5,.5),new Detection("person",.6,.3,.3,.5,.5),new Detection("person",.9,.8,.8,.9,.9)),dwell.observation(),6000).satisfied()).isFalse();
    }
    @Test void rejectsNonFiniteAndInvertedRegionsAndCountsOnlyMatchingObjects(){
        var r=rule();
        assertThatThrownBy(()->AiService.validate(new AiService.Rule(r.id(),r.cameraId(),r.name(),true,r.label(),Double.NaN,r.x1(),r.y1(),r.x2(),r.y2(),1,0,1,2,null,r.updatedAt()))).hasMessageContaining("Confidence");
        assertThatThrownBy(()->AiService.validate(new AiService.Rule(r.id(),r.cameraId(),r.name(),true,r.label(),.7,.8,0,.4,1,1,0,1,2,null,r.updatedAt()))).hasMessageContaining("rectangle");
        var multiple=new AiService.Rule(r.id(),r.cameraId(),r.name(),true,r.label(),.7,0,0,1,1,2,0,1,2,null,r.updatedAt());
        assertThat(AiRuleEvaluator.evaluate(multiple,"r1",List.of(new Detection("person",.9,.1,.1,.2,.2)),null,0).satisfied()).isFalse();
        assertThat(AiRuleEvaluator.evaluate(multiple,"r1",List.of(new Detection("person",.9,.1,.1,.2,.2),new Detection("person",.8,.6,.6,.7,.7)),null,0).satisfied()).isTrue();
    }
}
