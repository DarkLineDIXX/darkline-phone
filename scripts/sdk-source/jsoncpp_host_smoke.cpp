// Original synthetic host parsing smoke test for the reviewed JsonCpp pilot.
// This test does not depend on upstream fixtures.
#include <json/json.h>
#include <iostream>
#include <memory>
#include <string>

int main() {
    const std::string input = "{\"call\":{\"id\":7,\"active\":true},\"items\":[0,1,2],\"label\":\"DarkLine\"}";
    Json::CharReaderBuilder builder;
    std::unique_ptr<Json::CharReader> reader(builder.newCharReader());
    Json::Value value;
    std::string errors;
    if (!reader->parse(input.data(), input.data()+input.size(), &value, &errors)) {
        std::cerr << errors << '\n'; return 1;
    }
    if (value["call"]["id"].asInt()!=7 || !value["call"]["active"].asBool()
        || value["items"].size()!=3 || value["label"].asString()!="DarkLine") return 2;
    const std::string malformed = "{\"broken\":";
    Json::Value bad;
    if (reader->parse(malformed.data(), malformed.data()+malformed.size(), &bad, &errors)) return 3;
    Json::StreamWriterBuilder writer;
    writer["indentation"] = "";
    const std::string serialized = Json::writeString(writer, value);
    Json::Value roundtrip;
    if (!reader->parse(serialized.data(), serialized.data()+serialized.size(), &roundtrip, &errors)
        || roundtrip != value) return 4;
    std::cout << "JsonCpp " << JSONCPP_VERSION_STRING << " host smoke PASS\n";
    return 0;
}
