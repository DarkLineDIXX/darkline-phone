/* SPDX-License-Identifier: GPL-3.0-only
 * Original synthetic parser smoke; no downloaded grammar/vector fixtures. */
#include <cassert>
#include <iostream>
#include <list>
#include <memory>
#include <string>
#include <belr/abnf.h>
#include <belr/grammarbuilder.h>
int main() {
    belr::ABNFGrammarBuilder builder;
    auto grammar = builder.createFromAbnf("entry = \"DL-\" 2DIGIT\r\n",
                                          std::make_shared<belr::CoreRules>());
    assert(grammar);
    belr::DebugParser parser(grammar);
    parser.setObservedRules(std::list<std::string>{"entry"});
    std::size_t consumed = 0;
    auto accepted=parser.parseInput("entry","DL-42",&consumed);
    assert(accepted && consumed==5);
    consumed=0;
    auto rejected=parser.parseInput("entry","DL-xz",&consumed);
    assert(!rejected || consumed!=5);
    consumed=0;
    auto prefix=parser.parseInput("entry","DL-42x",&consumed);
    assert(!prefix || consumed!=6);
    std::cout << "Pinned Belr synthetic ABNF parser smoke PASS\n";
}
