/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.storage;

import java.util.ArrayList;
import java.util.List;

import javax.xml.stream.Location;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.storage.PlanLoadResult.Diagnostic;

/*************************************************************************************************/
/************************* Collect diagnostics during one plan file read *************************/
/*************************************************************************************************/

final class PlanLoadReport
{
  private final List<Diagnostic> m_diagnostics = new ArrayList<>(); // issues found while reading the file

  // saved text and its position for fields resolved after the reader advances
  record SavedAttribute( String value, int line, int column )
  {
    /******************************************** of *********************************************/
    static SavedAttribute of( XMLStreamReader xml, String value )
    {
      // snapshot the cursor location while it identifies the saved attribute
      Location location = xml.getLocation();
      return new SavedAttribute( value, location == null ? -1 : location.getLineNumber(),
          location == null ? -1 : location.getColumnNumber() );
    }
  }

  /****************************************** diagnostics ****************************************/
  List<Diagnostic> diagnostics()
  {
    // supply the collected entries for the load result to snapshot
    return m_diagnostics;
  }

  /******************************************** record *******************************************/
  void record( Location location, String section, String recordId, String field, String savedValue, String reason,
      String action )
  {
    // record data dropped or replaced during a successful read
    record( location, section, recordId, field, savedValue, reason, action, true );
  }

  /******************************************** record *******************************************/
  private void record( Location location, String section, String recordId, String field, String savedValue,
      String reason, String action, boolean changedSavedData )
  {
    // copy the position before advancing the XML reader
    int line = location == null ? -1 : location.getLineNumber();
    int column = location == null ? -1 : location.getColumnNumber();
    record( new Diagnostic( section, recordId, field, savedValue, line, column, reason, action, changedSavedData ) );
  }

  /******************************************** record *******************************************/
  void record( SavedAttribute attribute, String section, String recordId, String field, String reason, String action )
  {
    // use the saved position for a deferred field
    record( new Diagnostic( section, recordId, field, attribute.value(), attribute.line(), attribute.column(), reason,
        action, true ) );
  }

  /******************************************** record *******************************************/
  private void record( Diagnostic diagnostic )
  {
    // retain details in the load report, including the saved values
    m_diagnostics.add( diagnostic );
  }

  /************************************** unsupportedAttribute ***********************************/
  void unsupportedAttribute( XMLStreamReader xml, String section, String recordId, String field, String savedValue )
  {
    // report a saved attribute with no supported model field
    record( xml.getLocation(), section, recordId, field, savedValue, "Unsupported attribute", "Skipped the attribute" );
  }

  /*************************************** unsupportedElement ************************************/
  void unsupportedElement( XMLStreamReader xml, String section, String recordId )
  {
    // report the opening position and name of the subtree being skipped
    record( xml.getLocation(), section, recordId, xml.getName().toString(), null, "Unsupported element",
        "Skipped the element" );
  }

  /**************************************** unexpectedText ****************************************/
  void unexpectedText( XMLStreamReader xml, String section, String recordId )
  {
    // preserve text the attribute-based format would otherwise silently omit on save
    if ( xml.isCharacters() && !xml.isWhiteSpace() )
      record( xml.getLocation(), section, recordId, null, xml.getText(), "Unexpected text", "Ignored the text" );
  }

  /******************************************** notice *******************************************/
  void notice( Location location, String section, String field, String reason, String action )
  {
    // record a limitation present in the file without marking the loaded plan as repaired
    record( location, section, null, field, null, reason, action, false );
  }

  /******************************************** notice *******************************************/
  void notice( SavedAttribute saved, String section, String field, String reason, String action )
  {
    // use a saved position for a limitation that can only be recognised after resolving inputs
    record(
        new Diagnostic( section, null, field, saved.value(), saved.line(), saved.column(), reason, action, false ) );
  }

  /******************************************** append *******************************************/
  void append( PlanLoadReport report )
  {
    // keep recovery decisions from the final input resolution
    m_diagnostics.addAll( report.m_diagnostics );
  }

  /**************************************** recoveredSyntax ***************************************/
  void recoveredSyntax( XMLStreamException syntax, String section, String action )
  {
    // put the stopping location and the recovery summary first in the desktop report
    var location = syntax.getLocation();
    var issue = new Diagnostic( section, null, null, null, location == null ? -1 : location.getLineNumber(),
        location == null ? -1 : location.getColumnNumber(), syntax.getMessage(), action, true );
    m_diagnostics.addFirst( issue );
  }

  /********************************************* error *******************************************/
  void error( Location location, Exception failure )
  {
    // record why the reader stopped without a candidate
    String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    record( location, XmlLabels.XML_JPLANNER, null, null, null, reason, "Stopped loading the document", false );
  }
}
