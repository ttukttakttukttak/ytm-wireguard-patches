extension {
    name = "extensions/wireguard.mpe"
}

android {
    namespace = "app.ytmwg.extension"
}

dependencies {
    compileOnly(project(":cronet-stub"))
}
