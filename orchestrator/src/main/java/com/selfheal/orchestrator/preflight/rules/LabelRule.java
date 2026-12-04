package com.selfheal.orchestrator.preflight.rules;

import com.selfheal.orchestrator.preflight.PreflightContext;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import com.selfheal.orchestrator.preflight.PreflightRule;

import java.util.ArrayList;
import java.util.List;

/** PF-LABEL (ERROR, EC-22): a selfheal.* label has a wrong value. Found by discovery/LabelValidator. */
public final class LabelRule implements PreflightRule {

    @Override
    public List<PreflightFinding> check(PreflightContext context) {
        List<PreflightFinding> findings = new ArrayList<>();
        List<String> errors = context.service().labelErrors();
        for (int i = 0; i < errors.size(); i++) {
            String id = errors.size() == 1 ? "PF-LABEL" : "PF-LABEL-" + (i + 1);
            findings.add(PreflightFinding.error(context.service().name(), id, errors.get(i)));
        }
        return findings;
    }
}
