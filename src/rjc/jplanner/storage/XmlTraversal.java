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

import java.io.CharConversionException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.storage.PlanLoadReport.SavedAttribute;

/*************************************************************************************************/
/****************************** Shared traversal for plan file readers ***************************/
/*************************************************************************************************/

final class XmlTraversal
{
  // fields and opening position of a record whose references must be resolved later
  record SavedRecord( SavedAttribute position, Map<String, String> fields )
  {
    /******************************************** field ********************************************/
    SavedAttribute field( String name )
    {
      // report the original value at the record's opening position
      return new SavedAttribute( fields.get( name ), position.line(), position.column() );
    }

    /******************************************* describe *******************************************/
    SavedAttribute describe()
    {
      // preserve decoded fields when recovery excludes the entire record
      return new SavedAttribute( fields.toString(), position.line(), position.column() );
    }
  }

  /***************************************** constructor *****************************************/
  private XmlTraversal()
  {
    // keep XML traversal operations static
  }

  /**************************************** inputFailure ******************************************/
  static IOException inputFailure( XMLStreamException failure )
  {
    // the parser can wrap a failed source read as XML, while invalid character encoding is document damage
    Throwable cause = failure.getNestedException();
    if ( cause == null )
      cause = failure.getCause();
    while ( cause != null )
    {
      if ( cause instanceof IOException io && !( io instanceof CharConversionException ) )
        return io;
      cause = cause.getCause();
    }
    return null;
  }

  /****************************************** snapshot *******************************************/
  static SavedRecord snapshot( XMLStreamReader xml, PlanLoadReport report, String section, String id )
  {
    // copy the unqualified attributes before advancing the stream
    var fields = new LinkedHashMap<String, String>();
    for ( int i = 0; i < xml.getAttributeCount(); i++ )
    {
      String key = xml.getAttributeLocalName( i );
      String value = xml.getAttributeValue( i );
      if ( xml.getAttributeNamespace( i ) == null )
        fields.put( key, value );
      else
        report.unsupportedAttribute( xml, section, id, key, value );
    }
    return new SavedRecord( SavedAttribute.of( xml, null ), fields );
  }

  /**************************************** nonNegativeId *****************************************/
  static int nonNegativeId( String text, String field )
  {
    // require a numeric saved identity without allowing negative positions
    try
    {
      int id = Integer.parseInt( text );
      if ( id >= 0 )
        return id;
    }
    catch ( NumberFormatException ignored )
    {
      // supply a field-specific diagnostic below
    }
    throw new IllegalArgumentException( field + " must be a non-negative integer" );
  }

  /*************************************** skipForeignElement *************************************/
  static boolean skipForeignElement( XMLStreamReader xml, String namespace, PlanLoadReport report, String section,
      String recordId ) throws XMLStreamException
  {
    // a matching local name in an extension namespace has no meaning in the enclosing format
    if ( Objects.toString( namespace, "" ).equals( Objects.toString( xml.getNamespaceURI(), "" ) ) )
      return false;
    report.unsupportedElement( xml, section, recordId );
    skipElement( xml );
    return true;
  }

  /***************************************** skipElement *****************************************/
  static void skipElement( XMLStreamReader xml ) throws XMLStreamException
  {
    // advance from the current opening tag to its matching closing tag, leaving the next sibling unread
    if ( !xml.isStartElement() )
      throw new IllegalStateException( "XML reader must be positioned on a start element" );

    String element = xml.getLocalName();
    int depth = 1;
    while ( depth > 0 && xml.hasNext() )
    {
      xml.next();
      if ( xml.isStartElement() )
        depth++;
      else if ( xml.isEndElement() )
        depth--;
    }

    if ( depth != 0 )
      throw new XMLStreamException( "Failed to find end of element '" + element + "'", xml.getLocation() );
  }

  /**************************************** skipChildren *****************************************/
  static void skipChildren( XMLStreamReader xml, PlanLoadReport report, String section, String recordId )
      throws XMLStreamException
  {
    // report unsupported children of the current record before advancing to its closing tag
    String element = xml.getLocalName();
    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return;
      if ( xml.isStartElement() )
      {
        report.unsupportedElement( xml, section, recordId );
        skipElement( xml );
      }
      else
        report.unexpectedText( xml, section, recordId );
    }

    throw new XMLStreamException( "Failed to find end of element '" + element + "'", xml.getLocation() );
  }

  /*************************************** readEmptyRecord ***************************************/
  static boolean readEmptyRecord( XMLStreamReader xml ) throws XMLStreamException
  {
    // consume a result record and detect unsupported content without masking XML syntax errors
    boolean empty = true;
    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return empty;
      if ( xml.isStartElement() )
      {
        empty = false;
        skipElement( xml );
      }
      else if ( xml.isCharacters() && !xml.isWhiteSpace() )
        empty = false;
    }

    throw new XMLStreamException( "Failed to find end of result record", xml.getLocation() );
  }

}
