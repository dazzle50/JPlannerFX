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

import java.io.IOException;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/*************************************************************************************************/
/****************************** Shared traversal for plan file readers ***************************/
/*************************************************************************************************/

final class XmlTraversal
{
  /***************************************** constructor *****************************************/
  private XmlTraversal()
  {
    // keep XML traversal operations static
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

  /****************************************** readCount ******************************************/
  static int readCount( XMLStreamReader xml ) throws IOException
  {
    // read the count attribute from the current section's start element, which must be present and non-negative
    String value = xml.getAttributeValue( null, XmlLabels.XML_COUNT );
    if ( value == null )
      throw new IOException( "Missing '" + XmlLabels.XML_COUNT + "' attribute on '" + xml.getLocalName() + "'" );

    int count = Integer.parseInt( value );
    if ( count < 0 )
      throw new IOException( "Invalid count: " + count );
    return count;
  }
}
