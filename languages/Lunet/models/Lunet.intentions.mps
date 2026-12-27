<?xml version="1.0" encoding="UTF-8"?>
<model ref="r:7e2cef81-ec5d-4ca5-8fc6-cfaf99e787c1(Lunet.intentions)">
  <persistence version="9" />
  <languages>
    <use id="7866978e-a0f0-4cc7-81bc-4d213d9375e1" name="jetbrains.mps.lang.smodel" version="19" />
    <use id="d7a92d38-f7db-40d0-8431-763b0c3c9f20" name="jetbrains.mps.lang.intentions" version="1" />
  </languages>
  <imports>
    <import index="3ktp" ref="r:43e98fcd-fe7b-4f03-aaaa-523ad2b3d6d9(Lunet.structure)" />
    <import index="lo6" ref="020871ef-3e2b-480c-889a-a4dd95eaa004/java:lunet.mps(Lunet.runtime/)" />
  </imports>
  <registry>
    <language id="f3061a53-9226-4cc5-a443-f952ceaf5816" name="jetbrains.mps.baseLanguage">
      <concept id="1137021947720" name="jetbrains.mps.baseLanguage.structure.ConceptFunction" flags="in" index="2VMwT0">
        <child id="1137022507850" name="body" index="2VODD2" />
      </concept>
      <concept id="1070475926800" name="jetbrains.mps.baseLanguage.structure.StringLiteral" flags="nn" index="Xl_RD">
        <property id="1070475926801" name="value" index="Xl_RC" />
      </concept>
      <concept id="1081236700937" name="jetbrains.mps.baseLanguage.structure.StaticMethodCall" flags="nn" index="2YIFZM">
        <reference id="1144433194310" name="classConcept" index="1Pybhc" />
      </concept>
      <concept id="1068580123155" name="jetbrains.mps.baseLanguage.structure.ExpressionStatement" flags="nn" index="3clFbF">
        <child id="1068580123156" name="expression" index="3clFbG" />
      </concept>
      <concept id="1068580123136" name="jetbrains.mps.baseLanguage.structure.StatementList" flags="sn" stub="5293379017992965193" index="3clFbS">
        <child id="1068581517665" name="statement" index="3cqZAp" />
      </concept>
      <concept id="1204053956946" name="jetbrains.mps.baseLanguage.structure.IMethodCall" flags="ngI" index="1ndlxa">
        <reference id="1068499141037" name="baseMethodDeclaration" index="37wK5l" />
        <child id="1068499141038" name="actualArgument" index="37wK5m" />
      </concept>
      <concept id="1070534058343" name="jetbrains.mps.baseLanguage.structure.NullLiteral" flags="nn" index="10Nm6u" />
      <concept id="1197027756228" name="jetbrains.mps.baseLanguage.structure.DotExpression" flags="nn" index="2OqwBi">
        <child id="1197027771414" name="operand" index="2Oq$k0" />
        <child id="1197027833540" name="operation" index="2OqNvi" />
      </concept>
      <concept id="1145552977093" name="jetbrains.mps.baseLanguage.structure.GenericNewExpression" flags="nn" index="2ShNRf">
        <child id="1145553007750" name="creator" index="2ShVmc" />
      </concept>
      <concept id="1068498886294" name="jetbrains.mps.baseLanguage.structure.AssignmentExpression" flags="nn" index="37vLTI" />
      <concept id="1068580123152" name="jetbrains.mps.baseLanguage.structure.EqualsExpression" flags="nn" index="3clFbC" />
      <concept id="1081773326031" name="jetbrains.mps.baseLanguage.structure.BinaryOperation" flags="nn" index="3uHJSO">
        <child id="1081773367579" name="rightExpression" index="3uHU7w" />
        <child id="1081773367580" name="leftExpression" index="3uHU7B" />
      </concept>
      <concept id="1215693861676" name="jetbrains.mps.baseLanguage.structure.BaseAssignmentExpression" flags="nn" index="d038R">
        <child id="1068498886295" name="lValue" index="37vLTJ" />
        <child id="1068498886297" name="rValue" index="37vLTx" />
      </concept>
    </language>
    <language id="d7a92d38-f7db-40d0-8431-763b0c3c9f20" name="jetbrains.mps.lang.intentions">
      <concept id="1192794744107" name="jetbrains.mps.lang.intentions.structure.IntentionDeclaration" flags="ig" index="2S6QgY" />
      <concept id="1192794782375" name="jetbrains.mps.lang.intentions.structure.DescriptionBlock" flags="in" index="2S6ZIM" />
      <concept id="1192795911897" name="jetbrains.mps.lang.intentions.structure.ExecuteBlock" flags="in" index="2Sbjvc" />
      <concept id="1192796902958" name="jetbrains.mps.lang.intentions.structure.ConceptFunctionParameter_node" flags="nn" index="2Sf5sV" />
      <concept id="2522969319638091381" name="jetbrains.mps.lang.intentions.structure.BaseIntentionDeclaration" flags="ig" index="2ZfUlf">
        <child id="2522969319638093995" name="isApplicableFunction" index="2ZfVeh" />
        <property id="2522969319638091386" name="isAvailableInChildNodes" index="2ZfUl0" />
        <reference id="2522969319638198290" name="forConcept" index="2ZfgGC" />
        <child id="2522969319638198291" name="executeFunction" index="2ZfgGD" />
        <child id="2522969319638093993" name="descriptionFunction" index="2ZfVej" />
      </concept>
      <concept id="1192795771125" name="jetbrains.mps.lang.intentions.structure.IsApplicableBlock" flags="in" index="2SaL7w" />
    </language>
    <language id="ceab5195-25ea-4f22-9b92-103b95ca8c0c" name="jetbrains.mps.lang.core">
      <concept id="1169194658468" name="jetbrains.mps.lang.core.structure.INamedConcept" flags="ngI" index="TrEIO">
        <property id="1169194664001" name="name" index="TrG5h" />
      </concept>
    </language>
    <language id="18bc6592-03a6-4e29-a83a-7ff23bde13ba" name="jetbrains.mps.lang.editor">
      <concept id="1630016958697344083" name="jetbrains.mps.lang.editor.structure.IMenu_Concept" flags="ngI" index="2ZABuq">
        <child id="5991739802479788259" name="type" index="22hAXT" />
        <reference id="6591946374543067572" name="conceptDeclaration" index="aqKnT" />
      </concept>
    </language>
    <language id="7866978e-a0f0-4cc7-81bc-4d213d9375e1" name="jetbrains.mps.lang.smodel">
      <concept id="1138055754698" name="jetbrains.mps.lang.smodel.structure.SNodeType" flags="in" index="3Tqbb2">
        <reference id="1138405853777" name="concept" index="ehGHo" />
      </concept>
      <concept id="1138056143562" name="jetbrains.mps.lang.smodel.structure.SLinkAccess" flags="nn" index="3TrEf2">
        <reference id="1138056516764" name="link" index="3Tt5mk" />
      </concept>
      <concept id="1180636770613" name="jetbrains.mps.lang.smodel.structure.SNodeCreator" flags="nn" index="3zrR0B">
        <child id="1180636770616" name="createdType" index="3zrR0E" />
      </concept>
    </language>
  </registry>
  <node concept="2S6QgY" id="6pRunA00000">
    <property role="TrG5h" value="RunLunetFile" />
    <property role="2ZfUl0" value="true" />
    <ref role="2ZfgGC" to="3ktp:7cY1JcMv77Q" resolve="File" />
    <node concept="2S6ZIM" id="6pRunA00001" role="2ZfVej">
      <node concept="3clFbS" id="6pRunA00002" role="2VODD2">
        <node concept="3clFbF" id="6pRunA00003" role="3cqZAp">
          <node concept="Xl_RD" id="6pRunA00004" role="3clFbG">
            <property role="Xl_RC" value="Run Lunet File" />
          </node>
        </node>
      </node>
    </node>
    <node concept="2Sbjvc" id="6pRunA00005" role="2ZfgGD">
      <node concept="3clFbS" id="6pRunA00006" role="2VODD2">
        <node concept="3clFbF" id="6pRunA00007" role="3cqZAp">
          <node concept="2YIFZM" id="6pRunA00008" role="3clFbG">
            <ref role="37wK5l" to="lo6:~LunetRunner.show(org.jetbrains.mps.openapi.model.SNode)" resolve="show" />
            <ref role="1Pybhc" to="lo6:~LunetRunner" resolve="LunetRunner" />
            <node concept="2Sf5sV" id="6pRunA00009" role="37wK5m" />
          </node>
        </node>
      </node>
    </node>
  </node>
  <node concept="2S6QgY" id="6pElsI00001">
    <property role="TrG5h" value="AddElseBlock" />
    <property role="2ZfUl0" value="true" />
    <ref role="2ZfgGC" to="3ktp:7cY1JcMvC05" resolve="IfStatement" />
    <node concept="2S6ZIM" id="6pElsI00002" role="2ZfVej">
      <node concept="3clFbS" id="6pElsI00003" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00004" role="3cqZAp">
          <node concept="Xl_RD" id="6pElsI00005" role="3clFbG">
            <property role="Xl_RC" value="Add Else Block" />
          </node>
        </node>
      </node>
    </node>
    <node concept="2Sbjvc" id="6pElsI00006" role="2ZfgGD">
      <node concept="3clFbS" id="6pElsI00007" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00008" role="3cqZAp">
          <node concept="37vLTI" id="6pElsI00009" role="3clFbG">
            <node concept="2OqwBi" id="6pElsI00010" role="37vLTJ">
              <node concept="2Sf5sV" id="6pElsI00011" role="2Oq$k0" />
              <node concept="3TrEf2" id="6pElsI00012" role="2OqNvi">
                <ref role="3Tt5mk" to="3ktp:7cY1JcMvF07" resolve="elseBody" />
              </node>
            </node>
            <node concept="2ShNRf" id="6pElsI00013" role="37vLTx">
              <node concept="3zrR0B" id="6pElsI00014" role="2ShVmc">
                <node concept="3Tqbb2" id="6pElsI00015" role="3zrR0E">
                  <ref role="ehGHo" to="3ktp:7cY1JcMvz00" resolve="Block" />
                </node>
              </node>
            </node>
          </node>
        </node>
      </node>
    </node>
    <node concept="2SaL7w" id="6pElsI00016" role="2ZfVeh">
      <node concept="3clFbS" id="6pElsI00017" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00018" role="3cqZAp">
          <node concept="3clFbC" id="6pElsI00019" role="3clFbG">
            <node concept="2OqwBi" id="6pElsI00020" role="3uHU7B">
              <node concept="2Sf5sV" id="6pElsI00021" role="2Oq$k0" />
              <node concept="3TrEf2" id="6pElsI00022" role="2OqNvi">
                <ref role="3Tt5mk" to="3ktp:7cY1JcMvF07" resolve="elseBody" />
              </node>
            </node>
            <node concept="10Nm6u" id="6pElsI00023" role="3uHU7w" />
          </node>
        </node>
      </node>
    </node>
  </node>
  <node concept="2S6QgY" id="6pElsI00024">
    <property role="TrG5h" value="AddTypeAnnotation" />
    <property role="2ZfUl0" value="true" />
    <ref role="2ZfgGC" to="3ktp:7cY1JcMv786" resolve="VariableDeclaration" />
    <node concept="2S6ZIM" id="6pElsI00025" role="2ZfVej">
      <node concept="3clFbS" id="6pElsI00026" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00027" role="3cqZAp">
          <node concept="Xl_RD" id="6pElsI00028" role="3clFbG">
            <property role="Xl_RC" value="Add Type Annotation" />
          </node>
        </node>
      </node>
    </node>
    <node concept="2Sbjvc" id="6pElsI00029" role="2ZfgGD">
      <node concept="3clFbS" id="6pElsI00030" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00031" role="3cqZAp">
          <node concept="37vLTI" id="6pElsI00032" role="3clFbG">
            <node concept="2OqwBi" id="6pElsI00033" role="37vLTJ">
              <node concept="2Sf5sV" id="6pElsI00034" role="2Oq$k0" />
              <node concept="3TrEf2" id="6pElsI00035" role="2OqNvi">
                <ref role="3Tt5mk" to="3ktp:7cY1JcMvz02" resolve="typeAnnotation" />
              </node>
            </node>
            <node concept="2ShNRf" id="6pElsI00036" role="37vLTx">
              <node concept="3zrR0B" id="6pElsI00037" role="2ShVmc">
                <node concept="3Tqbb2" id="6pElsI00038" role="3zrR0E">
                  <ref role="ehGHo" to="3ktp:7cY1JcMvw00" resolve="Type" />
                </node>
              </node>
            </node>
          </node>
        </node>
      </node>
    </node>
    <node concept="2SaL7w" id="6pElsI00039" role="2ZfVeh">
      <node concept="3clFbS" id="6pElsI00040" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00041" role="3cqZAp">
          <node concept="3clFbC" id="6pElsI00042" role="3clFbG">
            <node concept="2OqwBi" id="6pElsI00043" role="3uHU7B">
              <node concept="2Sf5sV" id="6pElsI00044" role="2Oq$k0" />
              <node concept="3TrEf2" id="6pElsI00045" role="2OqNvi">
                <ref role="3Tt5mk" to="3ktp:7cY1JcMvz02" resolve="typeAnnotation" />
              </node>
            </node>
            <node concept="10Nm6u" id="6pElsI00046" role="3uHU7w" />
          </node>
        </node>
      </node>
    </node>
  </node>
  <node concept="2S6QgY" id="6pElsI00047">
    <property role="TrG5h" value="AddVarTypeAnnotation" />
    <property role="2ZfUl0" value="true" />
    <ref role="2ZfgGC" to="3ktp:7cY1JcMvM00" resolve="MutableVariableDeclaration" />
    <node concept="2S6ZIM" id="6pElsI00048" role="2ZfVej">
      <node concept="3clFbS" id="6pElsI00049" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00050" role="3cqZAp">
          <node concept="Xl_RD" id="6pElsI00051" role="3clFbG">
            <property role="Xl_RC" value="Add Type Annotation" />
          </node>
        </node>
      </node>
    </node>
    <node concept="2Sbjvc" id="6pElsI00052" role="2ZfgGD">
      <node concept="3clFbS" id="6pElsI00053" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00054" role="3cqZAp">
          <node concept="37vLTI" id="6pElsI00055" role="3clFbG">
            <node concept="2OqwBi" id="6pElsI00056" role="37vLTJ">
              <node concept="2Sf5sV" id="6pElsI00057" role="2Oq$k0" />
              <node concept="3TrEf2" id="6pElsI00058" role="2OqNvi">
                <ref role="3Tt5mk" to="3ktp:7cY1JcMvM04" resolve="typeAnnotation" />
              </node>
            </node>
            <node concept="2ShNRf" id="6pElsI00059" role="37vLTx">
              <node concept="3zrR0B" id="6pElsI00060" role="2ShVmc">
                <node concept="3Tqbb2" id="6pElsI00061" role="3zrR0E">
                  <ref role="ehGHo" to="3ktp:7cY1JcMvw00" resolve="Type" />
                </node>
              </node>
            </node>
          </node>
        </node>
      </node>
    </node>
    <node concept="2SaL7w" id="6pElsI00062" role="2ZfVeh">
      <node concept="3clFbS" id="6pElsI00063" role="2VODD2">
        <node concept="3clFbF" id="6pElsI00064" role="3cqZAp">
          <node concept="3clFbC" id="6pElsI00065" role="3clFbG">
            <node concept="2OqwBi" id="6pElsI00066" role="3uHU7B">
              <node concept="2Sf5sV" id="6pElsI00067" role="2Oq$k0" />
              <node concept="3TrEf2" id="6pElsI00068" role="2OqNvi">
                <ref role="3Tt5mk" to="3ktp:7cY1JcMvM04" resolve="typeAnnotation" />
              </node>
            </node>
            <node concept="10Nm6u" id="6pElsI00069" role="3uHU7w" />
          </node>
        </node>
      </node>
    </node>
  </node>
</model>

