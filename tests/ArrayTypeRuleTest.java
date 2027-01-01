import java.util.ArrayList;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** 保存モデルの構造契約。MPSの型推論エンジンを実行するテストではない。 */
public final class ArrayTypeRuleTest {
    private static int checks;
    private static void require(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var model = factory.newDocumentBuilder().parse(Path.of(
                "legacy/mps/languages/Lunet/models/Lunet.typesystem.mps").toFile());
        var xpath = XPathFactory.newInstance().newXPath();
        String lambdaCheck = "/model/node[@id='6p7Cx00071b']";
        require((Boolean) xpath.evaluate(lambdaCheck
                + "//node[@concept='3clFbF'][node[@concept='37vLTI']/node[@concept='2OqwBi']/node[@concept='3JvlWi']]"
                + "/following-sibling::node[@concept='3clFbJ']//node[@concept='3fqX7Q']//ref[@to='3ktp:7cY1JcMvw00']",
                model, XPathConstants.BOOLEAN),
                "Lambda inference context must be queried before unresolved parameter diagnosis");
        require((Boolean) xpath.evaluate(lambdaCheck + "//ref[@to='3ktp:7cY1JcMv783']",
                model, XPathConstants.BOOLEAN), "Lambda diagnostic includes enclosing call context");
        require((Boolean) xpath.evaluate(lambdaCheck
                + "//node[@concept='2MkqsV']/node[@role='1urrMF']/ref[@node='6p7Cx0006ff']",
                model, XPathConstants.BOOLEAN), "Unresolved lambda error remains anchored to parameter");
        // Duplicate BaseLanguage locals generate invalid Java and prevent the new
        // language (including unrelated new concepts) from being loaded by MPS.
        var behaviorModel = factory.newDocumentBuilder().parse(Path.of("legacy/mps/languages/Lunet/models/Lunet.behavior.mps").toFile());
        var statementLists = new ArrayList<Object>();
        // MPS renames import indices when it saves a model, so read the behavior model's from the imports
        String behaviorImport = xpath.evaluate("/model/imports/import[contains(@ref,'(Lunet.behavior)')]/@index", model);
        require(!behaviorImport.isEmpty(), "Typesystem imports the behavior model");
        for (var document : new Object[] {model, behaviorModel}) {
            var lists = (NodeList) xpath.evaluate("//node[@concept='3clFbS']", document, XPathConstants.NODESET);
            for (int i = 0; i < lists.getLength(); i++) statementLists.add(lists.item(i));
        }
        for (var statementList : statementLists) {
            Set<String> localNames = new HashSet<>();
            var declarations = (NodeList) xpath.evaluate(
                    "node[@concept='3cpWs8']/node[@role='3cpWs9']/property[@role='TrG5h']",
                    statementList, XPathConstants.NODESET);
            for (int j = 0; j < declarations.getLength(); j++) {
                String name = ((Element) declarations.item(j)).getAttribute("value");
                require(localNames.add(name), "Duplicate local in one generated Java block: " + name);
            }
        }
        require((Boolean) xpath.evaluate("/model/node[@id='6pFlN000001']//property[@value='precedingFlowStatements']",
                behaviorModel, XPathConstants.BOOLEAN), "Early return flow uses only preceding statements");
        require((Boolean) xpath.evaluate("/model/node[@id='6pFlN000001']//ref[@to='3ktp:7cY1JcMvA0b']",
                behaviorModel, XPathConstants.BOOLEAN), "Early return flow checks branch termination");
        for (String id : new String[]{"6p2Bt00004b", "6p2Bt0000a0", "6p1Ar00004d"}) {
            require((Boolean) xpath.evaluate("//node[@id='" + id + "']//ref[@to='3ktp:6p4Bd000001']",
                    model, XPathConstants.BOOLEAN), "Array/iteration operations consult declared bounds: " + id);
        }
        String safeMethod = "/model/node[property[@value='typeof_SafeMethodCall']]";
        for (String link : new String[]{"6pbMt000001", "6pbMt000002", "6pbMt000003",
                "e1JcMvOOCL5", "e1JcMvOOCL4", "cY1JcMvOOR1"}) {
            require((Boolean) xpath.evaluate(safeMethod + "//ref[@to='3ktp:" + link + "']",
                    model, XPathConstants.BOOLEAN), "Safe method signature and receiver ownership: " + link);
        }
        String safeFieldRule = "/model/node[property[@value='typeof_SafeFieldAccess']]";
        require((Boolean) xpath.evaluate(safeFieldRule + "//ref[@to='3ktp:e1JcMvOOCT0']",
                model, XPathConstants.BOOLEAN), "Safe field accepts class receivers");
        require((Boolean) xpath.evaluate(safeFieldRule + "//node[@concept='2$JKZl']//ref[@to='3ktp:e1JcMvOOCL5']",
                model, XPathConstants.BOOLEAN), "Safe field verifies inherited member ownership");
        require((Boolean) xpath.evaluate(safeFieldRule + "//node[@concept='2$JKZl']/node[@role='2$JKZa']//node[@concept='3JPx81']",
                model, XPathConstants.BOOLEAN), "Safe field traversal terminates on inheritance cycles");
        var safeFieldScope = factory.newDocumentBuilder().parse(Path.of(
                "legacy/mps/languages/Lunet/models/Lunet.constraints.mps").toFile());
        require((Boolean) xpath.evaluate("/model/node[@id='6p2Sf000000']//node[@concept='2$JKZl']"
                + "//ref[@to='3ktp:e1JcMvOOCL2']", safeFieldScope, XPathConstants.BOOLEAN),
                "Safe field completion includes inherited class fields");
        String safeCallRule = "/model/node[property[@value='typeof_SafeFunctionValueCall']]";
        require((Boolean) xpath.evaluate(safeCallRule + "//ref[@to='3ktp:6p8Sf000001']",
                model, XPathConstants.BOOLEAN), "Safe function call checks receiver type");
        require((Boolean) xpath.evaluate(safeCallRule + "//ref[@to='3ktp:6p8Sf000002']",
                model, XPathConstants.BOOLEAN), "Safe function call checks argument types and count");
        require((Boolean) xpath.evaluate(safeCallRule + "//node[@concept='2c44tf']//node[@role='11E3zi']",
                model, XPathConstants.BOOLEAN), "Safe function call constructs nullable result");
        require((Boolean) xpath.evaluate("/model/node[property[@value='typeof_FunctionLambdaExpression']]"
                + "//ref[@to='3ktp:6p8Sf000000']", model, XPathConstants.BOOLEAN),
                "Safe function arguments provide contextual lambda types");
        for (String name : new String[]{"typeof_FunctionType", "typeof_FunctionValueCall",
                "typeof_FunctionLambdaExpression", "check_ReturnStatement_function_lambda",
                "check_FunctionLambda_parameter_inference"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name
                    + "']]/node[@role='18ibNy']/node", model, XPathConstants.BOOLEAN),
                    "Structural function typing rule: " + name);
        }
        require((Boolean) xpath.evaluate("/model/node[@concept='35pCF_']"
                + "[property[@value='subtype_FunctionType_variance']]//node[@concept='1ZobV4']",
                model, XPathConstants.BOOLEAN), "Function variance is directional");
        require((Boolean) xpath.evaluate("/model/node[property[@value='typeof_FunctionValueCall']]"
                + "//ref[@to='3ktp:6p4Bd000001']", model, XPathConstants.BOOLEAN),
                "Callable type parameter uses its declared upper bound");
        for (String name : new String[]{"typeof_GenericFunctionCall", "typeof_GenericFunctionCall_inferred",
                "typeof_FunctionCall_inferred"}) {
            String directParameterConstraint = "/model/node[property[@value='" + name
                    + "']]//node[@concept='1Z5TYs'][not(ancestor::node[@concept='nvevp'])]"
                    + "[node[@role='1ZfhK$']//node[@concept='1Z2H0r']/node[@concept='37vLTw']]"
                    + "[node[@role='1ZfhKB']//ref[@to='3ktp:6p7Ft000001']]";
            require((Boolean) xpath.evaluate(directParameterConstraint, model, XPathConstants.BOOLEAN),
                    "Generic expected inputs must constrain lambda parameters before waiting for its type: " + name);
            require((Boolean) xpath.evaluate(directParameterConstraint
                    + "/ancestor::node[@concept='3clFbJ']/node[@role='3clFbw']//ref[@to='3ktp:7cY1JcMvA03']",
                    model, XPathConstants.BOOLEAN), "Contextual inference preserves explicit lambda annotations: " + name);
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name
                    + "']]//ref[@role='37wK5l'][starts-with(@to,'" + behaviorImport + ":')]",
                    model, XPathConstants.BOOLEAN), "Generic signatures use the shared substitution: " + name);
        }
        require(!(Boolean) xpath.evaluate("//node[@concept='arrayExpr']", model, XPathConstants.BOOLEAN),
                "Types containing type variables must be built with quotations, not node builders");
        for (String name : new String[] {"check_TypeParameter_upper_bound", "check_GenericFunctionCall_type_bounds"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name + "']]//ref[@to='3ktp:6p4Bd000001']",
                    model, XPathConstants.BOOLEAN), "Type parameter bound rule: " + name);
        }
        require((Boolean) xpath.evaluate("/model/node[property[@value='check_Function_expressionBody_compatible']]"
                + "//ref[@to='3ktp:6p4Bd000001']", model, XPathConstants.BOOLEAN), "Any bound participates in body compatibility");
        require((Boolean) xpath.evaluate("/model/node[property[@value='check_NullCoalescingAssignment']]"
                + "//ref[@to='3ktp:6p4Bd000001']", model, XPathConstants.BOOLEAN), "Any bound permits non-null generic fallback");
        for (String message : new String[] {"Type argument violates non-null Any bound", "Forwarded type parameter does not guarantee the required bound"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='check_GenericFunctionCall_type_bounds']]"
                    + "//property[@value='" + message + "']", model, XPathConstants.BOOLEAN), message);
        }
        for (String name : new String[] {"typeof_GenericFunctionCall", "typeof_TypeParameterType",
                "check_Generic_function_declaration", "typeof_FunctionCall_inferred", "check_TypeParameter_name"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name + "']]/node[@role='18ibNy']/node",
                    model, XPathConstants.BOOLEAN), "Explicit generic rule: " + name);
        }
        for (String name : new String[] {"subtype_TypeParameter_upper_bound",
                "subtype_Class_declared_supertypes", "subtype_Record_declared_interfaces"}) {
            require((Boolean) xpath.evaluate("/model/node[@concept='2sgARr'][property[@value='" + name
                    + "']]/node[@role='2sgrp5']//node[@concept='3cpWs6']", model, XPathConstants.BOOLEAN),
                    "Declared supertype rule returns a result: " + name);
        }
        require((Boolean) xpath.evaluate("/model/node[property[@value='subtype_TypeParameter_upper_bound']]"
                + "//node[@concept='2$JKZl']", model, XPathConstants.BOOLEAN),
                "Dependent and missing bound leaves cannot recursively become supertypes");
        for (String id : new String[] {"7cY1JcMvy17", "7cY1JcMvy37", "cY1JcMvA228", "cY1JcMvE075"}) {
            require((Boolean) xpath.evaluate("//node[@id='" + id + "'][@concept='1ZobV4']",
                    model, XPathConstants.BOOLEAN), "Directional operand/argument/return constraint: " + id);
        }
        require((Boolean) xpath.evaluate("//node[@id='7cY1JcMvy02'][@concept='1Z5TYs']",
                model, XPathConstants.BOOLEAN), "Arithmetic result still constructed by equality");
        for (String name : new String[] {"typeof_GenericFunctionCall_inferred", "typeof_FunctionCall_inferred"}) {
            var inference = xpath.evaluate("/model/node[property[@value='" + name + "']]", model, XPathConstants.NODE);
            require(inference != null, "Inference rule exists: " + name);
            require((Boolean) xpath.evaluate(".//node[@concept='1DcWWT']//node[@concept='1ZxtTE']", inference,
                    XPathConstants.BOOLEAN), "Fresh variable for each formal type parameter");
            require((Boolean) xpath.evaluate(".//property[@value='Cannot infer type argument from value parameters; provide explicit type arguments']",
                    inference, XPathConstants.BOOLEAN), "Return-only parameters require explicit arguments");
            require((Boolean) xpath.evaluate(".//node[@concept='nvevp']//ref[@to='3ktp:6p4Bd000001']",
                    inference, XPathConstants.BOOLEAN), "Inferred bounds checked after type resolution");
        }
        require(!(Boolean) xpath.evaluate("/model/node[property[@value='typeof_FunctionCall_inferred']]//ref[@to='3ktp:6p3Gt000023']",
                model, XPathConstants.BOOLEAN), "Ordinary calls do not access a GenericFunctionCall-only link");
        var genericCall = xpath.evaluate("/model/node[property[@value='typeof_GenericFunctionCall']]", model, XPathConstants.NODE);
        require((Boolean) xpath.evaluate("count(.//ref[@to='" + behaviorImport + ":6prSu000074']) >= 2",
                genericCall, XPathConstants.BOOLEAN), "Return and parameter types use the shared substitution");
        var behavior = factory.newDocumentBuilder().parse(Path.of("legacy/mps/languages/Lunet/models/Lunet.behavior.mps").toFile());
        String substitute = "//node[@id='6prSu000074']";
        for (String target : new String[] {"6p3Gt000010"}) {
            require((Boolean) xpath.evaluate(substitute + "//ref[@to='3ktp:" + target + "']",
                    behavior, XPathConstants.BOOLEAN), "Substitution replaces type parameters: " + target);
        }
        require((Boolean) xpath.evaluate("/model/node[property[@value='typeof_TypeParameterType']]//node[@concept='2$JKZl']",
                model, XPathConstants.BOOLEAN), "Type parameter position accepts array/nullable ancestors");
        for (String target : new String[] {"6p3Gt000021", "6p3Gt000022", "6p3Gt000023", "6p3Gt000030"}) {
            require((Boolean) xpath.evaluate(".//ref[@to='3ktp:" + target + "']",
                    genericCall, XPathConstants.BOOLEAN), "Generic substitution by declaration identity: " + target);
        }
        require((Boolean) xpath.evaluate("/model/node[property[@value='check_GenericFunctionCall_argument_count']]"
                + "//property[@value='Generic value argument count mismatch']", model, XPathConstants.BOOLEAN),
                "Explicit generic calls check their argument count with defaults");
        for (String message : new String[] {"Generic type argument count mismatch",
                "Generic function must belong to this File or an imported File"}) {
            require((Boolean) xpath.evaluate(".//property[@value='" + message + "']",
                    genericCall, XPathConstants.BOOLEAN), "Generic diagnostic: " + message);
        }
        require((Boolean) xpath.evaluate(".//node[@concept='22lmx$']//ref[@to='3ktp:6p3Gt000010']",
                genericCall, XPathConstants.BOOLEAN), "Unbounded T cannot silently become non-null Any");
        require(!(Boolean) xpath.evaluate(".//node[@concept='3fqX7Q']/node[@concept='3y3z36']",
                genericCall, XPathConstants.BOOLEAN), "Negated comparisons need valid BaseLanguage priority");
        // These assertions validate saved definitions, not the behavior of MPS inference.
        for (String name : new String[] {"typeof_AnyType", "typeof_SafeFieldAccess",
                "check_NullCoalescingAssignment", "check_Lambda_contextual_signature",
                "check_Function_required_return_annotation", "check_Parameter_required_annotation",
                "check_ReturnStatement_inferred_lambda"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name + "']]/node[@role='18ibNy']/node",
                    model, XPathConstants.BOOLEAN), "Phase 2 rule body: " + name);
        }
        // the flow walk is shared: both rules ask Expression.narrowingFact in the behavior model
        var smartCast = xpath.evaluate("/model/node[@id='7cY1JcMvx50']", model, XPathConstants.NODE);
        var flowWalk = xpath.evaluate("/model/node[@id='6pFlN000001']", behavior, XPathConstants.NODE);
        for (String target : new String[] {"7cY1JcMv786", "7cY1JcMvA01", "7cY1JcMvC07",
                "7cY1JcMvW20", "7cY1JcMvs01", "7cY1JcMvW22", "7cY1JcMvF07", "7cY1JcMvF05", "7cY1JcMvF02", "7cY1JcMvF03"}) {
            require((Boolean) xpath.evaluate(".//ref[@to='3ktp:" + target + "']",
                    flowWalk, XPathConstants.BOOLEAN), "Smart Cast identity/branch/stable target: " + target);
        }
        for (String name : new String[] {"typeof_VariableReference", "typeof_RecordFieldAccess"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name + "']]//ref[@to='" + behaviorImport + ":6pFlN000010']",
                    model, XPathConstants.BOOLEAN), "Shared narrowing is used by " + name);
        }
        require((Boolean) xpath.evaluate(".//node[@id='7cY1JcMvx59']", smartCast, XPathConstants.BOOLEAN),
                "Original variable reference equation retained");
        var sam = xpath.evaluate("/model/node[property[@value='check_Lambda_contextual_signature']]", model, XPathConstants.NODE);
        for (String message : new String[] {"Functional interface requires one abstract method",
                "Lambda argument count mismatch", "Lambda parameters do not support defaults"}) {
            require((Boolean) xpath.evaluate(".//property[@value='" + message + "']", sam, XPathConstants.BOOLEAN), message);
        }
        for (String name : new String[] {"check_NullableType_single_wrapper", "check_RecordFieldAccess_receiver",
                "check_ArrayLiteral_inferred_element"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name + "']]//node[@concept='2MkqsV']",
                    model, XPathConstants.BOOLEAN), "Phase 1 final diagnostic: " + name);
        }
        require((Boolean) xpath.evaluate("/model/node[@concept='18kY7G'][property[@value='check_ArrayLiteral_inferred_element']]"
                + "//node[@concept='3fqX7Q']//ref[@to='3ktp:7cY1JcMvw00']", model, XPathConstants.BOOLEAN), "Unresolved elements checked after inference");
        var contextualLoop = xpath.evaluate("/model/node[@id='cY1JcMvI120']/node[@role='18ibNy']/node[last()]",
                model, XPathConstants.NODE);
        for (String target : new String[] {"7cY1JcMvs00", "7cY1JcMvs01", "7cY1JcMv786",
                "7cY1JcMv788", "7cY1JcMvz02", "7cY1JcMvG2a", "7cY1JcMvG21"}) {
            require((Boolean) xpath.evaluate(".//ref[@to='3ktp:" + target + "']",
                    contextualLoop, XPathConstants.BOOLEAN), "Empty immutable reference context: " + target);
        }
        require((Boolean) xpath.evaluate("count(.//node[@concept='1Z5TYs']) = 1 and "
                + "count(.//node[@concept='3cmrfG']/property[@value='0']) = 1",
                contextualLoop, XPathConstants.BOOLEAN), "Only an empty initializer receives the annotation");
        var scopes = factory.newDocumentBuilder().parse(Path.of(
                "legacy/mps/languages/Lunet/models/Lunet.constraints.mps").toFile());
        for (String concept : new String[] {"7cY1JcMvR40", "cY1JcMvRFU0"}) {
            var scope = xpath.evaluate("/model/node[ref[@to='3ktp:" + concept + "']]", scopes, XPathConstants.NODE);
            require(scope != null, "Missing field scope " + concept);
            for (String target : new String[] {"7cY1JcMvR21", "7cY1JcMvz02", "7cY1JcMvM04",
                    "7cY1JcMvA03", "7cY1JcMvA09", "7cY1JcMvG2a"}) {
                require((Boolean) xpath.evaluate(".//ref[@to='3ktp:" + target + "']",
                        scope, XPathConstants.BOOLEAN), "Scope provenance " + target);
            }
            require((Boolean) xpath.evaluate(".//node[@concept='22lmx$']/node[@concept='3fqX7Q']",
                    scope, XPathConstants.BOOLEAN), "Keep unknown/class receiver fallback");
            require((Boolean) xpath.evaluate(".//ref[@to='3ktp:7cY1JcMvR11']",
                    scope, XPathConstants.BOOLEAN), "Field names use the original property");
        }
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvI120']//node[@concept='nvevp']"
                + "//ref[@to='3ktp:e1JcMvNUL01']", model, XPathConstants.BOOLEAN), "Loop annotation permits outer nullable promotion");
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvI120']//node[@concept='3clFbJ']"
                + "[node[@role='3clFbw'][@concept='17R0WA']]//node[@id='6p2Bt00005a']",
                model, XPathConstants.BOOLEAN), "Initializer-independent element inference only without annotation");
        for (String rootId : new String[] {"7cY1JcMvx30", "e1JcMvN0000", "e1JcMvN201b",
                "cY1JcMvA200", "cY1JcMvE000", "2vOOtype4x0", "e1JcMvPD000",
                "1JcMvRCT000", "fcMvPACK7x0", "2vOOtype7x0"}) {
            var compatibleRule = xpath.evaluate("/model/node[@id='" + rootId + "']", model, XPathConstants.NODE);
            require((Boolean) xpath.evaluate("count(.//node[@concept='nvevp']) >= 2",
                    compatibleRule, XPathConstants.BOOLEAN), "Expected/actual concrete guards: " + rootId);
            require((Boolean) xpath.evaluate(".//ref[@to='3ktp:e1JcMvNUL01']",
                    compatibleRule, XPathConstants.BOOLEAN), "Nullable base comparison: " + rootId);
        }
        for (String name : new String[] {"check_Function_expressionBody_compatible", "check_NamedArgument_compatible"}) {
            require((Boolean) xpath.evaluate("/model/node[property[@value='" + name + "']]//node[@concept='nvevp']",
                    model, XPathConstants.BOOLEAN), name);
        }
        var elvisRule = xpath.evaluate("/model/node[property[@value='check_Elvis_operand_types']]",
                model, XPathConstants.NODE);
        require(elvisRule != null, "Missing Elvis operand constraints");
        for (String contract : new String[] {"count(.//node[@concept='nvevp']) = 2",
                "count(.//node[@concept='1Z5TYs']) = 2",
                "count(.//node[@concept='2MkqsV']) = 1",
                ".//ref[@to='3ktp:e1JcMvNUL21']", ".//ref[@to='3ktp:e1JcMvNUL22']"}) {
            require((Boolean) xpath.evaluate(contract, elvisRule, XPathConstants.BOOLEAN), contract);
        }
        require((Boolean) xpath.evaluate("count(/model/node[property[@value='typeof_NullableType']]"
                + "//node[@concept='1Z5TYs']) = 1", model, XPathConstants.BOOLEAN), "Nullable self type");
        require((Boolean) xpath.evaluate("/model/node[property[@value='check_RecordType_scope']]"
                + "//ref[@to='" + behaviorImport + ":6pImB000010']", model, XPathConstants.BOOLEAN), "Record scope uses the File's visible declarations");
        for (String name : new String[] {"check_RecordFieldAccess_owner", "check_RecordFieldUpdate_owner",
                "check_RecordUpdate_receiver"}) {
            var recordRule = xpath.evaluate("/model/node[property[@value='" + name + "']]", model, XPathConstants.NODE);
            require(recordRule != null, "Missing " + name);
            for (String contract : new String[] {"count(.//node[@concept='nvevp']) = 1",
                    "count(.//node[@concept='2MkqsV']) = 1", ".//node[@concept='3clFbJ']"}) {
                require((Boolean) xpath.evaluate(contract, recordRule, XPathConstants.BOOLEAN), name + contract);
            }
        }
        require((Boolean) xpath.evaluate("count(/model/node[property[@value='check_RecordUpdate_duplicates']]"
                + "//node[@concept='1DcWWT']) = 2", model, XPathConstants.BOOLEAN), "Duplicate update identity traversal");
        // Literal-only length checking must not guess dynamic lengths or reject scalar broadcasting.
        var shapes = xpath.evaluate("/model/node[@id='cY1JcMvI110']", model, XPathConstants.NODE);
        for (String contract : new String[] {
                "count(.//node[@concept='34oBXx']) = 2",
                "count(.//node[@concept='1mIQ4w']) = 2",
                "count(.//node[@concept='1PxgMI']) = 2",
                "count(.//node[@concept='2MkqsV']) = 1",
                "count(.//ref[@to='3ktp:7cY1JcMvG21']) = 2",
                "count(.//node[@concept='1Z2H0r']) = 0" }) {
            require((Boolean) xpath.evaluate(contract, shapes, XPathConstants.BOOLEAN), contract);
        }
        require((Boolean) xpath.evaluate(
                "count(/model/node[@id='1JcMvRT4000']//node[@concept='1Z5TYs']) = 1",
                model, XPathConstants.BOOLEAN), "RecordType must have a self-type equation");
        Set<String> ids = new HashSet<>();
        var nodes = model.getElementsByTagName("node");
        for (int i = 0; i < nodes.getLength(); i++) {
            require(ids.add(((Element) nodes.item(i)).getAttribute("id")), "Duplicate node ID");
        }
        var refs = (NodeList) xpath.evaluate("//ref[@node]", model, XPathConstants.NODESET);
        for (int i = 0; i < refs.getLength(); i++) {
            require(ids.contains(((Element) refs.item(i)).getAttribute("node")), "Unresolved local reference");
        }
        var rule = xpath.evaluate("/model/node[@id='cY1JcMvI100']", model, XPathConstants.NODE);
        require(rule != null, "Missing array rule");
        // Equations belong to inference, not a non-typesystem checking rule.
        require(((Element) rule).getAttribute("concept").equals("1YbPZF"), "Expected inference rule");
        String[] contracts = {
            "count(.//node[@concept='1DcWWT']) = 1",
            "count(.//node[@concept='1Z5TYs']) = 1",
            "count(.//node[@concept='1Z2H0r']) = 2",
            "count(.//node[@concept='34jXtK']) = 0",
            "count(.//ref[@to='3ktp:7cY1JcMvG21']) = 1",
            ".//node[@concept='3cpWsn'][property[@value='previous']]/node[@concept='10Nm6u'][@role='33vP2m']",
            ".//node[@concept='3clFbJ']/node[@concept='3y3z36']/node[@concept='10Nm6u']",
            ".//node[@concept='3clFbJ']/node[@role='3clFbx']/node[@concept='1Z5TYs']",
            ".//node[@concept='37vLTI']/node[@role='37vLTJ']/ref[@node = //node[property[@value='previous']]/@id]",
            ".//node[@concept='37vLTI']/node[@role='37vLTx']/ref[@node = //node[property[@value='element']]/@id]",
            ".//node[@role='1ZfhK$']//ref[@node = //node[property[@value='previous']]/@id]",
            ".//node[@role='1ZfhKB']//ref[@node = //node[property[@value='element']]/@id]"
        };
        for (String contract : contracts) {
            require((Boolean) xpath.evaluate(contract, rule, XPathConstants.BOOLEAN), contract);
        }
        // Construction must use one shared type variable, including an empty literal.
        var literal = xpath.evaluate("/model/node[@id='cY1JcMvI000']", model, XPathConstants.NODE);
        String[] construction = {
            "count(.//node[@concept='1ZxtTE']) = 1",
            "count(.//node[@concept='1Z$b5t']) = 2",
            "count(.//node[@concept='1Z5TYs']) = 2",
            "count(.//node[@concept='1DcWWT']) = 1",
            "count(.//node[@concept='2c44tf']/node[@concept='11Ho$y']) = 1",
            "count(.//node[@role='11Ho$x']/node[@concept='2c44te']) = 1",
            "count(.//node[@concept='34jXtK']) = 0",
            "count(node[@role='18ibNy']/node[@concept='1Z5TYs']) = 1",
            "count(.//node[@concept='1DcWWT']//node[@concept='1Z5TYs']) = 1"
        };
        for (String contract : construction) {
            require((Boolean) xpath.evaluate(contract, literal, XPathConstants.BOOLEAN), contract);
        }
        var typeVars = (NodeList) xpath.evaluate(".//ref[@role='1Z$eMM']", literal, XPathConstants.NODESET);
        String declaration = xpath.evaluate(".//node[@concept='1ZxtTE']/@id", literal);
        for (int i = 0; i < typeVars.getLength(); i++) {
            require(((Element) typeVars.item(i)).getAttribute("node").equals(declaration),
                    "Array construction and element constraint must share the type variable");
        }
        // Access constrains the receiver to Array<typeof(access)>, without inspecting an unresolved type.
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvI010']//node[@concept='2c44te']"
                + "//node[@concept='1Z2H0r']//ref[@node='cY1JcMvI011']", model, XPathConstants.BOOLEAN),
                "Access result must be the receiver's element type");
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvI010']//node[@concept='3clFbJ']"
                + "/node[@role='3clFbw']//ref[@to='3ktp:7cY1JcMvG23']", model, XPathConstants.BOOLEAN),
                "Missing receiver guard");
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvH110']//node[@concept='3clFbJ']"
                + "/node[@role='3clFbw']//ref[@to='3ktp:7cY1JcMvG24']", model, XPathConstants.BOOLEAN),
                "Missing index guard");
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvI020']//node[@concept='1Z5TYs']"
                + "/node[@role='1ZfhKB']//ref[@node='cY1JcMvI021']", model, XPathConstants.BOOLEAN),
                "Explicit ArrayType must retain its nested element type");
        // Scalar equations cannot run before the left type is known, or for array operands.
        require((Boolean) xpath.evaluate("/model/node[@id='7cY1JcMvy00']//node[@concept='nvevp']"
                + "/node[@role='nvhr_']/node[@concept='3clFbJ']/node[@role='3clFbw'][@concept='3fqX7Q']"
                + "//ref[@to='3ktp:7cY1JcMvG31']", model, XPathConstants.BOOLEAN), "Scalar/array rule collision");
        require((Boolean) xpath.evaluate("count(/model/node[@id='cY1JcMvI030']//node[@concept='nvevp']) = 2",
                model, XPathConstants.BOOLEAN), "Both arithmetic operand types must be awaited");
        var waits = (NodeList) xpath.evaluate("//node[@concept='nvevp']", model, XPathConstants.NODESET);
        for (int i = 0; i < waits.getLength(); i++) {
            require((Boolean) xpath.evaluate("property[@role='2Z_7o9'][@value='true']",
                    waits.item(i), XPathConstants.BOOLEAN), "Empty array operands need shallow type resolution");
            require((Boolean) xpath.evaluate("node[@role='2X0Ygz']/node[@role='1tU5fm']",
                    waits.item(i), XPathConstants.BOOLEAN), "when-concrete variable requires a type child");
        }
        // Pre-generation failures reported by MPS: a property is not a child/reference link.
        var structure = factory.newDocumentBuilder().parse(Path.of(
                "legacy/mps/languages/Lunet/models/Lunet.structure.mps").toFile());
        var links = (NodeList) xpath.evaluate("//ref[@role='3Tt5mk' or @role='3TtcxE' or @role='arrayLink']",
                model, XPathConstants.NODESET);
        for (int i = 0; i < links.getLength(); i++) {
            String target = ((Element) links.item(i)).getAttribute("to");
            if (!target.startsWith("3ktp:")) continue;
            String concept = xpath.evaluate("//node[@id='" + target.substring(5) + "']/@concept", structure);
            require(concept.equals("1TJgyj"), "Link access targets a non-link declaration: " + target);
        }
        for (String ruleId : new String[]{"cY1JcMvI000", "cY1JcMvI010"}) {
            require((Boolean) xpath.evaluate("/model/node[@id='" + ruleId + "']//node[@concept='2c44te']"
                    + "/node[@concept='10QFUN']/node[@role='10QFUM']//ref[@to='3ktp:7cY1JcMvw00']",
                    model, XPathConstants.BOOLEAN), "Quoted element must explicitly adapt node<> to node<Type>");
        }
        for (String ruleId : new String[]{"1JcMvLBK000", "1JcMvLCT000"}) {
            require((Boolean) xpath.evaluate("count(/model/node[@id='" + ruleId + "']"
                    + "//node[@concept='1Wc70l']/node[@role='3uHU7w'][@concept='1Wc70l']) = 0",
                    model, XPathConstants.BOOLEAN), "Right-nested conjunction requires explicit parentheses");
        }
        String[][] arrayInputs = {
            {"cY1JcMvH100", "7cY1JcMvG26"},
            {"cY1JcMvS000", "7cY1JcMvS01"},
            {"e1JcMvSR000", "7cY1JcMvS11"},
            {"1JcMvDST000", "1JcMvDST001"},
            {"1JcMvSRT000", "1JcMvSRT001"}
        };
        for (String[] input : arrayInputs) {
            String equation = "/model/node[@id='" + input[0] + "']//node[@concept='1ZobV4']"
                    + "[node[@role='1ZfhK$']//ref[@to='3ktp:" + input[1] + "']]"
                    + "[node[@role='1ZfhKB']//node[@concept='11Ho$y']]";
            require((Boolean) xpath.evaluate(equation, model, XPathConstants.BOOLEAN),
                    "Array operation must constrain its actual receiver to Array<T>: " + input[0]);
            require((Boolean) xpath.evaluate(equation + "/ancestor::node[@concept='3clFbJ']"
                    + "/node[@role='3clFbw']//ref[@to='3ktp:" + input[1] + "']",
                    model, XPathConstants.BOOLEAN), "Array input constraint must guard missing receiver");
        }
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvS000']//node[@concept='2c44te']"
                + "//ref[@to='3ktp:7cY1JcMvw01']", model, XPathConstants.BOOLEAN), "Reduction requires Int elements");
        require((Boolean) xpath.evaluate("/model/node[@id='1JcMvSRT000']//node[@concept='nvevp']"
                + "//node[@concept='2MkqsV']", model, XPathConstants.BOOLEAN), "Sorted must diagnose unsupported element types");
        for (String scalar : new String[]{"7cY1JcMvw01", "7cY1JcMvw02"}) {
            require((Boolean) xpath.evaluate("/model/node[@id='1JcMvSRT000']//node[@concept='1mIQ4w']"
                    + "//ref[@to='3ktp:" + scalar + "']", model, XPathConstants.BOOLEAN), "Sorted permits Int and String");
        }
        // for and in discriminate the inferred container type, including references and function results.
        for (String ruleId : new String[]{"cY1JcMvI120", "1JcMvLIN000"}) {
            String base = "/model/node[@id='" + ruleId + "']";
            require(xpath.evaluate(base + "/@concept", model).equals("1YbPZF"), "Iterable equations require inference rules");
            require((Boolean) xpath.evaluate(base + "//node[@concept='nvevp']/node[@role='nvjzm'][@concept='1Z2H0r']",
                    model, XPathConstants.BOOLEAN), "Must inspect inferred type, not RangeExpression syntax");
            require((Boolean) xpath.evaluate(base + "//node[@concept='1mIQ4w']//ref[@to='3ktp:6p2Rg000001']",
                    model, XPathConstants.BOOLEAN), "Missing IntRange branch");
            require((Boolean) xpath.evaluate(base + "//node[@concept='2c44te']//node[@concept='1Z$b5t']",
                    model, XPathConstants.BOOLEAN), "Array element must share the loop/item type variable");
        }
        require((Boolean) xpath.evaluate("/model/node[@id='7cY1JcMvx30']/node[@role='18ibNy']/node[@concept='3clFbJ']"
                + "/node[@role='3clFbw'][@concept='3fqX7Q']//node[@concept='1mfA1w']",
                model, XPathConstants.BOOLEAN), "Loop binding must not inherit the unused initializer type");
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvI120']//ref[@to='3ktp:7cY1JcMvz02']",
                model, XPathConstants.BOOLEAN), "Loop annotation must still constrain the element type");
        require((Boolean) xpath.evaluate("/model/node[@id='cY1JcMvH130']//ref[@to='3ktp:6p2Rg000001']",
                model, XPathConstants.BOOLEAN), "Range expression needs a first-class type");
        require((Boolean) xpath.evaluate("/model/node[@id='6p2Rg000001']/ref[@role='1TJDcQ'][@node='7cY1JcMvw00']",
                structure, XPathConstants.BOOLEAN), "IntRangeType must extend Lunet Type");
        var editors = factory.newDocumentBuilder().parse(Path.of("legacy/mps/languages/Lunet/models/Lunet.editor.mps").toFile());
        require((Boolean) xpath.evaluate("/model/node[ref[@to='3ktp:6p2Rg000001']]//property[@value='IntRange']",
                editors, XPathConstants.BOOLEAN), "Range type needs an editor");
        Set<String> concepts = new HashSet<>();
        Set<String> roles = new HashSet<>();
        var registry = (NodeList) xpath.evaluate("/model/registry/language/concept", model, XPathConstants.NODESET);
        for (int i = 0; i < registry.getLength(); i++) {
            Element entry = (Element) registry.item(i);
            require(concepts.add(entry.getAttribute("index")), "Duplicate concept index");
            var members = entry.getChildNodes();
            for (int j = 0; j < members.getLength(); j++) {
                if (members.item(j) instanceof Element member) roles.add(member.getAttribute("index"));
            }
        }
        for (int i = 0; i < nodes.getLength(); i++) {
            Element entry = (Element) nodes.item(i);
            require(concepts.contains(entry.getAttribute("concept")), "Unregistered concept");
            if (entry.hasAttribute("role")) require(roles.contains(entry.getAttribute("role")), "Unregistered child role");
        }
        System.out.println("PASS: array rule structure and local references (" + checks
                + " checks); MPS type inference NOT executed");
    }
}
