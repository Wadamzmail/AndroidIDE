/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.mutwakil.androidide.lsp.java.visitors;

import static dev.mutwakil.androidide.lsp.java.utils.JavaParserUtils.getSimpleName;

import com.github.javaparser.ast.expr.Name;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.printer.DefaultPrettyPrinterVisitor;
import com.github.javaparser.printer.SourcePrinter;
import com.github.javaparser.printer.configuration.PrinterConfiguration;

public class PrettyPrintingVisitor extends DefaultPrettyPrinterVisitor {

  public PrettyPrintingVisitor(PrinterConfiguration configuration) {
    super(configuration);
  }

  public PrettyPrintingVisitor(PrinterConfiguration configuration, SourcePrinter printer) {
    super(configuration, printer);
  }

  @Override
  public void visit(Name n, Void arg) {
    printOrphanCommentsBeforeThisChildNode(n);
    printComment(n.getComment(), arg);
    printer.print(n.getIdentifier());
    printOrphanCommentsEnding(n);
  }

  @Override
  public void visit(SimpleName n, Void arg) {
    printOrphanCommentsBeforeThisChildNode(n);
    printComment(n.getComment(), arg);

    String identifier = n.getIdentifier();
    printer.print(getSimpleName(identifier));
  }

  @Override
  public void visit(ClassOrInterfaceType n, Void arg) {
    printOrphanCommentsBeforeThisChildNode(n);
    printComment(n.getComment(), arg);

    printAnnotations(n.getAnnotations(), false, arg);

    n.getName().accept(this, arg);

    if (n.isUsingDiamondOperator()) {
      printer.print("<>");
    } else {
      printTypeArgs(n, arg);
    }
  }
}
