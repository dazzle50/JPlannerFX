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

import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.resources.Resource.FIELD;
import rjc.jplanner.plan.resources.Resources;
import rjc.jplanner.storage.PlanLoadReport.SavedAttribute;
import rjc.jplanner.storage.XmlTraversal.SavedRecord;
import rjc.table.Utils;
import rjc.table.data.types.Date;

/*************************************************************************************************/
/************************ Reads and resolves sparse saved resource definitions ********************/
/*************************************************************************************************/

final class XmlResourceReader
{
  private static final String SECTION = XmlLabels.XML_RES_DATA; // section used for resource diagnostics

  // changes that matter when saved task assignments and allocations are restored
  record Recovery( Set<String> ambiguousTags, Set<Resource> changedResources, Set<Integer> excludedRows )
  {
  }

  private final ArrayList<SavedAttribute>           m_counts    = new ArrayList<>();     // saved extents in source order
  private final LinkedHashMap<Integer, SavedRecord> m_rows      = new LinkedHashMap<>(); // original records keyed by row
  private final HashSet<Integer>                    m_conflicts = new HashSet<>();       // IDs claimed by incompatible definitions
  private final HashSet<String>                     m_lostTags  = new HashSet<>();       // tags whose original participants could not be established

  /******************************************** read *********************************************/
  void read( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // retain complete resource definitions before checking counts or allocating row slots
    String namespace = xml.getNamespaceURI();
    var header = XmlTraversal.snapshot( xml, report, SECTION, null );
    for ( var field : header.fields().entrySet() )
      if ( !XmlLabels.XML_COUNT.equals( field.getKey() ) )
        report.record( header.field( field.getKey() ), SECTION, null, field.getKey(), "Unsupported attribute",
            "Skipped the attribute" );
    m_counts.add( header.field( XmlLabels.XML_COUNT ) );

    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return;
      if ( !xml.isStartElement() )
      {
        report.unexpectedText( xml, SECTION, null );
        continue;
      }
      if ( XmlTraversal.skipForeignElement( xml, namespace, report, SECTION, null ) )
        continue;
      if ( XmlLabels.XML_RESOURCE.equals( xml.getLocalName() ) )
        readRow( xml, report );
      else
      {
        report.unsupportedElement( xml, SECTION, null );
        XmlTraversal.skipElement( xml );
      }
    }
    throw new XMLStreamException( "Failed to find end of resource data", xml.getLocation() );
  }

  /******************************************* readRow ********************************************/
  private void readRow( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // report entire conflicting records and prevent either copy from becoming a reference target
    var saved = XmlTraversal.snapshot( xml, report, SECTION, null );
    String text = saved.field( XmlLabels.XML_ID ).value();
    XmlTraversal.skipChildren( xml, report, SECTION, text );
    int id;
    try
    {
      id = XmlTraversal.nonNegativeId( text, "Resource ID" );
      if ( id >= Resources.MAX_SAVED_ROWS )
        throw new IllegalArgumentException( "Resource ID exceeds the supported row limit" );
    }
    catch ( IllegalArgumentException failure )
    {
      addLostTags( saved, m_lostTags );
      report.record( saved.describe(), SECTION, text, XmlLabels.XML_ID, failure.getMessage(), "Excluded the resource" );
      return;
    }

    var previous = m_rows.putIfAbsent( id, saved );
    if ( m_conflicts.contains( id ) || previous != null && !previous.fields().equals( saved.fields() ) )
    {
      String reason = "Conflicting definitions for resource ID " + id;
      if ( m_conflicts.add( id ) )
      {
        if ( id != 0 )
          addLostTags( previous, m_lostTags );
        report.record( previous.describe(), SECTION, text, XmlLabels.XML_ID, reason, "Excluded the resource" );
      }
      if ( id != 0 )
        addLostTags( saved, m_lostTags );
      report.record( saved.describe(), SECTION, text, XmlLabels.XML_ID, reason, "Excluded the resource" );
    }
    else if ( previous != null )
      report.record( saved.describe(), SECTION, text, XmlLabels.XML_ID, "Repeated identical resource definition",
          "Kept one definition" );
  }

  /******************************************* resolve ********************************************/
  Recovery resolve( Plan plan, XmlDayCalendarReader calendars, PlanLoadReport report )
  {
    // decode named records and validate their identities together before installing any rows
    var accepted = new LinkedHashMap<Integer, Resource>();
    var changed = new HashSet<Resource>();
    var ambiguous = new HashSet<>( m_lostTags );
    for ( var entry : m_rows.entrySet() )
    {
      int id = entry.getKey();
      if ( m_conflicts.contains( id ) )
        continue;
      var saved = entry.getValue();
      var resource = new Resource();
      String initials = saved.field( XmlLabels.XML_INITIALS ).value();
      if ( initials != null )
      {
        String problem = resource.setValue( FIELD.Initials.ordinal(), initials, true );
        if ( problem != null )
        {
          report.record( saved.field( XmlLabels.XML_INITIALS ), SECTION, Integer.toString( id ), XmlLabels.XML_INITIALS,
              problem, id == 0 ? "Kept the legacy blank Unassigned slot" : "Could not identify the resource" );
        }
        else if ( !initials.equals( resource.getInitials() ) )
        {
          report.record( saved.field( XmlLabels.XML_INITIALS ), SECTION, Integer.toString( id ), XmlLabels.XML_INITIALS,
              "Initials required cleaning", "Used '" + resource.getInitials() + "'" );
        }
      }
      if ( resource.isBlank() )
      {
        if ( id != 0 || saved.fields().size() > 1 )
        {
          if ( id != 0 )
            addLostTags( saved, ambiguous );
          report.record( saved.describe(), SECTION, Integer.toString( id ), XmlLabels.XML_INITIALS,
              "Resource has no usable initials",
              id == 0 ? "Kept the legacy blank Unassigned slot" : "Excluded the resource and kept its row blank" );
        }
        continue;
      }

      if ( decodeFields( plan, calendars, report, id, saved, resource, ambiguous ) )
        changed.add( resource );
      accepted.put( id, resource );
    }

    var excluded = new HashSet<>( m_rows.keySet() );
    excluded.removeAll( accepted.keySet() );
    var conflicts = Resources.findTagConflicts( accepted );
    for ( var conflict : conflicts )
      if ( conflict.field() == FIELD.Initials && excluded.add( conflict.row() ) )
      {
        var saved = m_rows.get( conflict.row() );
        addLostTags( saved, ambiguous );
        report.record( saved.describe(), SECTION, Integer.toString( conflict.row() ), XmlLabels.XML_INITIALS,
            "Initials '" + conflict.tag() + "' also identify resource " + conflict.otherRow(),
            "Excluded the resource and kept its row blank" );
      }

    for ( var conflict : conflicts )
      if ( conflict.field() != FIELD.Initials && !excluded.contains( conflict.row() )
          && !excluded.contains( conflict.otherRow() ) )
      {
        ambiguous.add( conflict.tag() );
        var resource = accepted.get( conflict.row() );
        resource.setValue( conflict.field().ordinal(), null, true );
        report.record( m_rows.get( conflict.row() ).field( tagField( conflict.field() ) ), SECTION,
            Integer.toString( conflict.row() ), tagField( conflict.field() ),
            "Tag also identifies the initials of resource " + conflict.otherRow(),
            "Cleared the tag and treated saved references to it as ambiguous" );
      }

    for ( int id : excluded )
      changed.remove( accepted.remove( id ) );
    int extent = extent( report, accepted.keySet() );
    plan.getResources().installRows( extent, accepted );
    return new Recovery( ambiguous, changed, excluded );
  }

  /******************************************* extent *********************************************/
  private int extent( PlanLoadReport report, Set<Integer> accepted )
  {
    // use the valid counts and known saved positions while bounding sparse allocation
    int extent = 1;
    for ( int id : accepted )
      extent = Math.max( extent, id + 1 );

    int declared = 0;
    for ( var saved : m_counts )
      try
      {
        int count = Integer.parseInt( saved.value() );
        if ( count < 1 || count > Resources.MAX_SAVED_ROWS )
          throw new NumberFormatException();
        declared = Math.max( declared, count );
      }
      catch ( NumberFormatException ignored )
      {
        // report invalid counts once the final extent is known
      }

    extent = Math.max( extent, declared );
    for ( var saved : m_counts )
      if ( !isCount( saved.value(), extent ) )
        report.record( saved, SECTION, null, XmlLabels.XML_COUNT,
            "Saved count is invalid or does not contain all recovered rows", "Used " + extent + " resource rows" );
    if ( m_counts.size() > 1 )
      report.record( m_counts.getLast(), SECTION, null, XmlLabels.XML_COUNT, "Multiple resource sections",
          "Combined the saved rows into one resource table" );
    return extent;
  }

  /******************************************* isCount ********************************************/
  private static boolean isCount( String saved, int expected )
  {
    // compare numeric values so harmless leading zeroes do not trigger recovery
    try
    {
      return Integer.parseInt( saved ) == expected;
    }
    catch ( NumberFormatException ignored )
    {
      return false;
    }
  }

  /***************************************** decodeFields *****************************************/
  private static boolean decodeFields( Plan plan, XmlDayCalendarReader calendars, PlanLoadReport report, int row,
      SavedRecord saved, Resource resource, Set<String> ambiguous )
  {
    // decode independent properties, then apply the dates in start-to-end order
    String id = Integer.toString( row );
    boolean changed = false;
    for ( var entry : saved.fields().entrySet() )
    {
      String name = entry.getKey();
      String value = entry.getValue();
      if ( XmlLabels.XML_ID.equals( name ) || XmlLabels.XML_INITIALS.equals( name )
          || XmlLabels.XML_START.equals( name ) || XmlLabels.XML_END.equals( name )
          || XmlLabels.XML_CALENDAR.equals( name ) )
        continue;
      FIELD field = switch ( name )
      {
        case XmlLabels.XML_NAME -> FIELD.Name;
        case XmlLabels.XML_ORG -> FIELD.Organisation;
        case XmlLabels.XML_GROUP -> FIELD.Group;
        case XmlLabels.XML_ROLE -> FIELD.Role;
        case XmlLabels.XML_ALIAS -> FIELD.Alias;
        case XmlLabels.XML_AVAIL -> FIELD.Available;
        case XmlLabels.XML_COMMENT -> FIELD.Comment;
        default -> null;
      };

      if ( field == null )
        report.record( saved.field( name ), SECTION, id, name, "Unsupported attribute", "Skipped the attribute" );
      else if ( field == FIELD.Available )
      {
        try
        {
          var amount = XmlHundredths.parse( value, 9_999_999, "Resource availability" );
          resource.setValue( field.ordinal(), amount.value() / 100.0, true );
          if ( amount.rounded() )
          {
            changed = true;
            report.record( saved.field( name ), SECTION, id, name,
                "Availability uses more precision than the model stores",
                "Used " + XmlHundredths.format( amount.value() ) );
          }
        }
        catch ( IllegalArgumentException failure )
        {
          changed = true;
          report.record( saved.field( name ), SECTION, id, name, failure.getMessage(), "Used availability 0" );
        }
      }
      else
      {
        String problem = resource.setValue( field.ordinal(), value, true );
        if ( problem != null )
        {
          if ( field != FIELD.Comment && row != 0 )
            ambiguous.add( Utils.clean( value ) );
          report.record( saved.field( name ), SECTION, id, name, problem, "Left the field unset" );
        }
        else if ( field != FIELD.Comment && !value.equals( resource.getValue( field.ordinal() ) ) )
          report.record( saved.field( name ), SECTION, id, name, "Resource tag required cleaning",
              "Used '" + resource.getValue( field.ordinal() ) + "'" );
      }
    }

    changed |= applyDate( report, saved, id, resource, XmlLabels.XML_START, FIELD.Start );
    changed |= applyDate( report, saved, id, resource, XmlLabels.XML_END, FIELD.End );
    var reference = saved.field( XmlLabels.XML_CALENDAR );
    if ( reference.value() != null )
      try
      {
        int calendarId = XmlTraversal.nonNegativeId( reference.value(), "Calendar ID" );
        var calendar = calendars.calendar( calendarId );
        if ( calendar == null )
          throw new IllegalArgumentException( "No usable calendar has saved ID " + calendarId );
        resource.setValue( FIELD.Calendar.ordinal(), calendar, true );
        changed |= calendars.changed( calendar );
      }
      catch ( IllegalArgumentException failure )
      {
        changed = true;
        var fallback = plan.getDefaultCalendar();
        report.record( reference, SECTION, id, XmlLabels.XML_CALENDAR, failure.getMessage(),
            fallback == null ? "Left the explicit calendar unset. The plan has no default calendar"
                : "Used the default calendar '" + fallback.getName() + "'" );
      }
    return changed;
  }

  /****************************************** applyDate *******************************************/
  private static boolean applyDate( PlanLoadReport report, SavedRecord saved, String id, Resource resource, String name,
      FIELD field )
  {
    // retain a valid start when an incompatible or unreadable end is present
    var value = saved.field( name );
    if ( value.value() == null )
      return false;
    try
    {
      String problem = resource.setValue( field.ordinal(), Date.parse( value.value() ), true );
      if ( problem != null )
        throw new IllegalArgumentException( problem );
      return false;
    }
    catch ( IllegalArgumentException | DateTimeException | ArithmeticException failure )
    {
      report.record( value, SECTION, id, name, failure.getMessage(), "Left the availability " + name + " unbounded" );
      return true;
    }
  }

  /***************************************** addLostTags ******************************************/
  private static void addLostTags( SavedRecord row, Set<String> ambiguous )
  {
    // an overlapping tag must not silently bind to the remaining subset of a lost resource group
    for ( FIELD field : new FIELD[] { FIELD.Initials, FIELD.Name, FIELD.Organisation, FIELD.Group, FIELD.Role,
        FIELD.Alias } )
    {
      String text = row.fields().get( tagField( field ) );
      if ( text != null && !text.isBlank() )
        ambiguous.add( Utils.clean( text ) );
    }
  }

  /******************************************* tagField *******************************************/
  private static String tagField( FIELD field )
  {
    // map a model tag back to the saved attribute for the report
    return switch ( field )
    {
      case Initials -> XmlLabels.XML_INITIALS;
      case Name -> XmlLabels.XML_NAME;
      case Organisation -> XmlLabels.XML_ORG;
      case Group -> XmlLabels.XML_GROUP;
      case Role -> XmlLabels.XML_ROLE;
      case Alias -> XmlLabels.XML_ALIAS;
      default -> throw new IllegalArgumentException( "Not a resource identity field " + field );
    };
  }
}
