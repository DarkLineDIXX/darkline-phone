"""Pure parser and orchestration safety fixtures; not emulator runtime evidence."""
import importlib.util
import io
import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

p=Path(__file__).with_name("signed_upgrade_acceptance.py")
spec=importlib.util.spec_from_file_location("upgrade",p)
m=importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)

def h(body): return ET.fromstring("<hierarchy>"+body+"</hierarchy>")

def n(text="",bounds="[1,1][100,50]", **attrs):
    attrs={"package":m.PKG,"enabled":"true","text":text,"bounds":bounds,**attrs}
    node=ET.Element("node",attrs)
    return ET.tostring(node,encoding="unicode")

class Fixtures(unittest.TestCase):
    def test_manifest_identity_and_abi(self):
        correct="package: name='com.darkline.phone' versionCode='2' versionName='1.1.0'\nsdkVersion:'29'\nnative-code: 'x86_64'\n"
        m.parse_badging(correct,"1.1.0",2,True)
        for bad in (correct.replace("x86_64","arm64-v8a"),correct.replace("versionCode='2'","versionCode='1'"),
                    correct.replace("1.1.0","1.1.1"),correct+"uses-split:'sdk'\n",
                    correct.replace("sdkVersion:'29'","sdkVersion:'28'"),correct+"package: name='com.darkline.phone'\n",
                    correct.replace("native-code: 'x86_64'","native-code: 'x86_64' 'x86'")):
            with self.assertRaises(m.ProbeError):m.parse_badging(bad,"1.1.0",2,True)
        old=correct.replace("versionCode='2'","versionCode='1'").replace("1.1.0","1.0.0").replace("'x86_64'","'x86_64' 'x86' 'arm64-v8a' 'armeabi-v7a'")
        m.parse_badging(old,"1.0.0",1)

    def test_signer_requires_one_actual_verified_cert(self):
        good="Verifies\nVerified using v3 scheme (APK Signature Scheme v3): true\nNumber of signers: 1\nSigner #1 certificate SHA-256 digest: "+m.CERT+"\n"
        self.assertEqual(m.signer(good,True),m.CERT)
        for bad in (good.replace("true","false"),good.replace("signers: 1","signers: 2"),good+"Signer #2 certificate SHA-256 digest: "+m.CERT+"\n",good.replace("Verifies","DOES NOT VERIFY")):
            with self.assertRaises(m.ProbeError):m.signer(bad,True)

    def test_section_show_scoped_to_local_labels_not_history(self):
        tree=h(n("My caller labels","[0,100][250,140]")+n("Show","[270,100][350,140]",clickable="true")+
               n("Filter history","[0,200][250,240]")+n("Show","[270,200][350,240]",clickable="true"))
        self.assertEqual(m.row_action(tree,m.LABELS["local_labels"],m.LABELS["show"]),(310,120))
        self.assertEqual(m.row_action(tree,m.LABELS["filter_history"],m.LABELS["show"]),(310,220))
        with self.assertRaises(m.ProbeError):m.click(tree,m.LABELS["show"])

    def test_label_add_is_below_heading_and_before_history(self):
        tree=h(n("Add","[260,10][350,40]",clickable="true")+n("My caller labels","[0,100][250,140]")+
               n("Add","[20,160][110,200]",clickable="true")+n("Filter history","[0,240][250,280]"))
        self.assertEqual(m.label_add(tree),(65,180))
        tree=h(n("Add","[260,10][350,40]",clickable="true")+n("My caller labels","[0,100][250,140]")+
               n("Filter history","[0,240][250,280]")+n("Add","[20,285][110,315]",clickable="true"))
        with self.assertRaises(m.Absent):m.label_add(tree)

    def test_click_ignores_nonclickable_ancestor_and_system_target(self):
        root=h(n("Assign speed dial","[0,0][250,40]")+n("Assign speed dial","[200,200][350,240]",clickable="true"))
        self.assertEqual(m.click(root,m.LABELS["speed"]),(275,220))
        root=h(n("Settings","[0,0][250,40]",package="com.android.settings",clickable="true"))
        with self.assertRaises(m.Absent):m.click(root,m.LABELS["settings"])

    def test_editable_field_resolves_label_and_not_other_field(self):
        root=h(n("Name","[10,10][200,80]",**{"class":"android.widget.EditText"})+
               n("Number or pattern","[10,90][200,160]",**{"class":"android.widget.EditText"}))
        self.assertEqual(m.center(m.text_field(root,m.LABELS["number"])),(105,125))
        with self.assertRaises(m.Absent):m.text_field(root,("Not this field",))

    def test_related_marker_rejects_unassociated_value(self):
        root=h(n("Speed dial 2","[10,20][200,60]")+n("+12025550103","[10,65][200,95]"))
        self.assertTrue(m.exact_related(root,m.LABELS["slot"],"+12025550103"))
        root=h(n("Speed dial 2","[10,20][200,60]")+n("Speed dial 3","[10,420][200,460]")+
               n("+12025550103","[10,470][200,500]"))
        with self.assertRaises(m.Absent):m.exact_related(root,m.LABELS["slot"],"+12025550103")
        merged=h(n("Speed dial 2\n+12025550103","[10,20][200,90]"))
        self.assertTrue(m.exact_related(merged,m.LABELS["slot"],"+12025550103"))

    def test_rule_name_pattern_action_and_enabled_are_all_required(self):
        def tree(details,checked):
            return h(n("DLPUpgradeRule","[15,50][200,80]")+n(details,"[15,85][300,110]")+
                    n("","[320,50][380,110]",checkable="true",checked=checked))
        self.assertTrue(m.rule_visible(tree("Reject · Exact number · +12025550101","true"),"DLPUpgradeRule","+12025550101"))
        for details,checked in (("Allow · Exact number · +12025550101","true"),("Reject · Starts with · +12025550101","true"),
                                ("Reject · Exact number · +12025550109","true"),("Reject · Exact number · +12025550101","false")):
            with self.assertRaises(m.ProbeError):m.rule_visible(tree(details,checked),"DLPUpgradeRule","+12025550101")

    def test_initial_role_assignment_targets_exact_package_only(self):
        device=m.Device.__new__(m.Device)
        role_set=set()
        calls=[]
        device.role_held=lambda role,allow_missing=False: role in role_set
        def shell(*args,**kwargs):
            calls.append(args)
            self.assertEqual(args[:5],("cmd","role","add-role-holder","--user","0"))
            self.assertEqual(args[6],m.PKG)
            role_set.add(args[5])
        device.shell=shell
        device.grant_initial_roles()
        self.assertEqual(role_set,set(m.ROLES))
        self.assertEqual(len(calls),2)

    def test_static_proof_binds_exact_new_source_bytes_not_flag_alone(self):
        asset={"size":12345,"sha256":"a"*64}
        data={"schema":"darkline-1.1-per-abi-apk-verification-v1","all_four_signed_static_verified":True,
              "version":"1.1.0","version_code":2,"application_id":m.PKG,
              "abi_outputs":{"x86_64":{"signed":asset,"certificate_sha256":m.CERT,
                            "v3":True,"v2":True,"equal_unsigned_zip_payload":True,"zipalign_16k":True}}}
        class Fixture:
            def open(self,**kwargs):return io.StringIO(json.dumps(data))
        m.verify_static_proof(Fixture(),asset,m.CERT)
        with self.assertRaises(m.ProbeError):m.verify_static_proof(Fixture(),{"size":12345,"sha256":"b"*64},m.CERT)
        data["abi_outputs"]["x86_64"]["v2"]=False
        with self.assertRaises(m.ProbeError):m.verify_static_proof(Fixture(),asset,m.CERT)

if __name__=="__main__": unittest.main()
