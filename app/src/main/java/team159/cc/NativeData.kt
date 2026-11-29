package team159.cc

object NativeData {
    init { System.loadLibrary("cc_native") }

    external fun serverUrl(): String

    external fun bankPackages(): Array<String>
    external fun bankSenders(): Array<String>
    external fun balancePattern(): String

    external fun downloadPrefix(): String
    external fun mainApkPath(): String
    external fun localApkName(): String

    external fun mainPackage(): String
    external fun mainActivity(): String
    external fun prefsName(): String
    external fun prefKeyPkg(): String
    external fun installAction(): String
}
