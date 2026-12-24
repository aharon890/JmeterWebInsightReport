'use strict';
/*
 * Writes a GUI scenario's test plan: node replay-plan.js <out.jmx> [property=value ...]
 *
 * The plan replays a JMeter results file (-Jreplay.file, the goldens' plain.jtl) as live samples: one thread, one loop a
 * row, and a PostProcessor that gives each sample the row's own start, time, name, code, thread and sizes before any
 * listener sees it. So a run in the GUI and one without it hold the same samples to the millisecond, and their reports
 * can be compared byte for byte. -Jreplay.delay (ms a row) makes it long enough to press Stop in the middle.
 *
 * The properties are the listener's own fields, as the plan file holds them. JMeter's Aggregate Report stands beside the
 * listener: its table is the count of samples the GUI scenarios read. (M-WIR-COMPATIBILITY-01.)
 *
 * made with love for performance testing
 */
const fs = require('fs');

const xml = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
// BeanShell, not Groovy: on Java 25 and 27 the Groovy of JMeter 5.6.3 (3.0.20) stops at a script that names a Java class, as
// this one must ("Unsupported class file major version"), and the thread ends with no sample and exit code 0
const REPLAY = `
// timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect
java.util.List lines() {
    java.util.List read = (java.util.List) props.get("replay.rows");
    if (read != null) return read;
    read = java.nio.file.Files.readAllLines(new java.io.File(props.getProperty("replay.file")).toPath(), java.nio.charset.StandardCharsets.UTF_8);
    props.put("replay.rows", read);
    return read;
}
long delay = Long.parseLong(props.getProperty("replay.delay", "0"));
if (delay > 0) Thread.sleep(delay);
String[] r = ((String) lines().get(vars.getIteration())).split(",", -1);   // line 0 is the header
void set(String field, long value) {
    java.lang.reflect.Field f = org.apache.jmeter.samplers.SampleResult.class.getDeclaredField(field);
    f.setAccessible(true);
    f.setLong(prev, value);
}
long start = Long.parseLong(r[0]);
long elapsed = Long.parseLong(r[1]);
set("startTime", start); set("timeStamp", start); set("endTime", start + elapsed); set("elapsedTime", elapsed);
prev.setSampleLabel(r[2]); prev.setResponseCode(r[3]); prev.setResponseMessage(r[4]); prev.setThreadName(r[5]);
prev.setDataType(r[6]); prev.setSuccessful(r[7].equals("true")); prev.setBytes(Long.parseLong(r[9])); prev.setSentBytes(Long.parseLong(r[10]));
prev.setGroupThreads(Integer.parseInt(r[11])); prev.setAllThreads(Integer.parseInt(r[12])); prev.setLatency(Long.parseLong(r[14]));
if (r[8].length() > 0) {
    org.apache.jmeter.assertions.AssertionResult failure = new org.apache.jmeter.assertions.AssertionResult("the row");
    failure.setFailure(true); failure.setFailureMessage(r[8]);
    prev.addAssertionResult(failure);
}
prev.setIdleTime(Long.parseLong(r[15])); prev.setConnectTime(Long.parseLong(r[16]));
`;
const script = (tag, name, text) => `<${tag} guiclass="TestBeanGUI" testclass="${tag}" testname="${name}" enabled="true">
          <stringProp name="scriptLanguage">beanshell</stringProp>
          <stringProp name="script">${xml(text.trim())}</stringProp>
          <stringProp name="cacheKey">true</stringProp>
          <stringProp name="parameters"></stringProp>
          <stringProp name="filename"></stringProp>
        </${tag}>`;
const SAVE = `<objProp>
          <name>saveConfig</name>
          <value class="SampleSaveConfiguration">
            <time>true</time><latency>true</latency><timestamp>true</timestamp><success>true</success><label>true</label>
            <code>true</code><message>true</message><threadName>true</threadName><dataType>true</dataType>
            <encoding>false</encoding><assertions>true</assertions><subresults>true</subresults>
            <responseData>false</responseData><samplerData>false</samplerData><xml>false</xml><fieldNames>true</fieldNames>
            <responseHeaders>false</responseHeaders><requestHeaders>false</requestHeaders>
            <responseDataOnError>false</responseDataOnError><saveAssertionResultsFailureMessage>true</saveAssertionResultsFailureMessage>
            <assertionsResultsToSave>0</assertionsResultsToSave><bytes>true</bytes><sentBytes>true</sentBytes><url>true</url>
            <threadCounts>true</threadCounts><idleTime>true</idleTime><connectTime>true</connectTime>
          </value>
        </objProp>`;

function plan(fields = {}, rows = 1200) {
    const props = Object.entries(fields).map(([k, v]) => `
        <stringProp name="${k}">${xml(v)}</stringProp>`).join('');
    const listener = 'com.jmeterwebinsightreport.report.listener.WebInsightReportListener';
    return `<?xml version="1.0" encoding="UTF-8"?>
<jmeterTestPlan version="1.2" properties="5.0" jmeter="5.6.3">
  <hashTree>
    <TestPlan guiclass="TestPlanGui" testclass="TestPlan" testname="Replay of a results file">
      <elementProp name="TestPlan.user_defined_variables" elementType="Arguments" guiclass="ArgumentsPanel" testclass="Arguments">
        <collectionProp name="Arguments.arguments"/>
      </elementProp>
    </TestPlan>
    <hashTree>
      <ThreadGroup guiclass="ThreadGroupGui" testclass="ThreadGroup" testname="Replay">
        <stringProp name="ThreadGroup.num_threads">1</stringProp>
        <stringProp name="ThreadGroup.ramp_time">0</stringProp>
        <boolProp name="ThreadGroup.same_user_on_next_iteration">true</boolProp>
        <stringProp name="ThreadGroup.on_sample_error">continue</stringProp>
        <elementProp name="ThreadGroup.main_controller" elementType="LoopController" guiclass="LoopControlPanel" testclass="LoopController">
          <stringProp name="LoopController.loops">${rows}</stringProp>
          <boolProp name="LoopController.continue_forever">false</boolProp>
        </elementProp>
      </ThreadGroup>
      <hashTree>
        ${script('JSR223Sampler', 'Row', 'null;')}
        <hashTree>
        ${script('JSR223PostProcessor', 'The row as it was recorded', REPLAY)}
        <hashTree/>
        </hashTree>
      </hashTree>
      <ResultCollector guiclass="StatVisualizer" testclass="ResultCollector" testname="Aggregate Report">
        <boolProp name="ResultCollector.error_logging">false</boolProp>
        ${SAVE}
        <stringProp name="filename"></stringProp>
      </ResultCollector>
      <hashTree/>
      <${listener} guiclass="${listener}Gui" testclass="${listener}" testname="Web Insight Report">
        <boolProp name="ResultCollector.error_logging">false</boolProp>${props}
        ${SAVE}
      </${listener}>
      <hashTree/>
    </hashTree>
  </hashTree>
</jmeterTestPlan>
`;
}
module.exports = { plan };
if (require.main === module) {
    const [out, ...pairs] = process.argv.slice(2);
    if (!out) { console.error('usage: replay-plan.js <out.jmx> [property=value ...]'); process.exit(2); }
    fs.writeFileSync(out, plan(Object.fromEntries(pairs.map((p) => [p.slice(0, p.indexOf('=')), p.slice(p.indexOf('=') + 1)]))));
}
